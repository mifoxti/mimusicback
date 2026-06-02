package com.example.features.tracks

import com.example.database.AlbumTracks
import com.example.database.ListenEvents
import com.example.database.PlaylistTracks
import com.example.database.RecommendationEvents
import com.example.database.Thoughts
import com.example.database.TrackGenres
import com.example.database.TrackLikes
import com.example.database.Tracks
import com.example.database.Users
import com.example.database.UserNowPlaying
import com.example.services.TrackGenreService
import com.example.config.uploadMaxBytes
import com.example.utils.audioFileForTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.utils.coverBase64ForApiList
import com.example.utils.currentUserId
import com.example.utils.deleteTrackMediaFiles
import com.example.utils.persistEmbeddedCoverFromMp3File
import com.example.utils.artistsDisplay
import com.example.utils.parseArtistsField
import com.example.utils.primaryArtist
import com.example.utils.readTrackCoverBytes
import java.time.OffsetDateTime
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.plugins.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.lowerCase
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction
import org.jetbrains.exposed.sql.update

@Serializable
data class TrackGenresPutReceive(
    val genreSlugs: List<String>,
    val normalizeWeights: Boolean = false,
)

@Serializable
data class TrackMetadataUpdateReceive(
    val title: String? = null,
    val artist: String? = null,
)

private sealed class DeleteTrackOutcome {
    data object Missing : DeleteTrackOutcome()
    data object Forbidden : DeleteTrackOutcome()
    data class Deleted(val audioStorageKey: String?, val coverStorageKey: String?) : DeleteTrackOutcome()
}

fun Application.configureTrackRouting() {
    routing {
        get("/tracks") {
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 200) ?: 100
            val tracks = newSuspendedTransaction {
                Tracks.selectAll()
                    .orderBy(Tracks.id, SortOrder.DESC)
                    .limit(limit)
                    .map { it }
            }
            val ids = tracks.map { it[Tracks.id] }
            val genreMap = TrackGenreService.loadGenreSlugsForTracks(ids)
            val uploaderIds = tracks.map { it[Tracks.uploaderUserId] }.distinct()
            val nickById = newSuspendedTransaction {
                if (uploaderIds.isEmpty()) emptyMap()
                else Users.selectAll()
                    .where { Users.id inList uploaderIds }
                    .associate { it[Users.id] to (it[Users.nickname].trim()) }
            }
            val out = tracks.map {
                val uid = it[Tracks.uploaderUserId]
                TrackRemote(
                    id = it[Tracks.id].toInt(),
                    title = it[Tracks.title],
                    artist = it[Tracks.artists].artistsDisplay().ifBlank { null },
                    duration = it[Tracks.durationMs]?.div(1000),
                    cover = coverBase64ForApiList(it[Tracks.audioStorageKey], it[Tracks.coverStorageKey]),
                    genres = genreMap[it[Tracks.id]].orEmpty(),
                    uploaderUserId = uid.toInt(),
                    uploaderNickname = nickById[uid]?.takeIf { n -> n.isNotEmpty() },
                )
            }
            call.respond(out)
        }

        get("/tracks/recent-uploaders") {
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 20) ?: 8
            val myUserId = call.currentUserId()?.toLong()
            val out = newSuspendedTransaction {
                val rows = Tracks.selectAll()
                    .orderBy(Tracks.id, SortOrder.DESC)
                    .limit(limit * 4)
                    .toList()
                val seen = mutableSetOf<Long>()
                val result = mutableListOf<RecentUploaderRemote>()
                for (row in rows) {
                    val uid = row[Tracks.uploaderUserId]
                    if (myUserId != null && uid == myUserId) continue
                    if (!seen.add(uid)) continue
                    val nick = Users.selectAll()
                        .where { Users.id eq uid }
                        .singleOrNull()
                        ?.get(Users.nickname)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: "user_$uid"
                    result.add(RecentUploaderRemote(userId = uid.toInt(), nickname = nick))
                    if (result.size >= limit) break
                }
                result
            }
            call.respond(out)
        }

        get("/tracks/{id}") {
            val trackId = call.parameters["id"]?.toLongOrNull() ?: run {
                call.respond(HttpStatusCode.BadRequest, "Invalid track id")
                return@get
            }
            val (row, uploaderNick) = newSuspendedTransaction {
                val r = Tracks.selectAll().where { Tracks.id eq trackId }.singleOrNull()
                    ?: return@newSuspendedTransaction null
                val uid = r[Tracks.uploaderUserId]
                val nick = Users.selectAll().where { Users.id eq uid }.singleOrNull()
                    ?.get(Users.nickname)
                r to nick
            } ?: run {
                call.respond(HttpStatusCode.NotFound, "Track not found")
                return@get
            }
            val genres = TrackGenreService.loadGenreSlugsForTracks(listOf(trackId))[trackId].orEmpty()
            call.respond(
                TrackRemote(
                    id = row[Tracks.id].toInt(),
                    title = row[Tracks.title],
                    artist = row[Tracks.artists].artistsDisplay().ifBlank { null },
                    duration = row[Tracks.durationMs]?.div(1000),
                    cover = coverBase64ForApiList(row[Tracks.audioStorageKey], row[Tracks.coverStorageKey]),
                    genres = genres,
                    uploaderUserId = row[Tracks.uploaderUserId].toInt(),
                    uploaderNickname = uploaderNick?.takeIf { it.isNotBlank() }
                        ?: "user_${row[Tracks.uploaderUserId]}",
                ),
            )
        }

        delete("/tracks/{id}") {
            val uid = call.currentUserId()?.toLong() ?: run {
                call.respond(HttpStatusCode.Unauthorized, "Missing or invalid token")
                return@delete
            }
            val trackId = call.parameters["id"]?.toLongOrNull() ?: run {
                call.respond(HttpStatusCode.BadRequest, "Invalid track id")
                return@delete
            }
            val outcome = newSuspendedTransaction {
                val row = Tracks.selectAll().where { Tracks.id eq trackId }.singleOrNull()
                    ?: return@newSuspendedTransaction DeleteTrackOutcome.Missing
                if (row[Tracks.uploaderUserId] != uid) {
                    return@newSuspendedTransaction DeleteTrackOutcome.Forbidden
                }
                val audio = row[Tracks.audioStorageKey]
                val cover = row[Tracks.coverStorageKey]
                ListenEvents.deleteWhere { ListenEvents.trackId eq trackId }
                UserNowPlaying.update({ UserNowPlaying.trackId eq trackId }) {
                    it[UserNowPlaying.trackId] = null
                }
                TrackGenres.deleteWhere { TrackGenres.trackId eq trackId }
                TrackLikes.deleteWhere { TrackLikes.trackId eq trackId }
                PlaylistTracks.deleteWhere { PlaylistTracks.trackId eq trackId }
                AlbumTracks.deleteWhere { AlbumTracks.trackId eq trackId }
                Thoughts.update({ Thoughts.attachmentTrackId eq trackId }) {
                    it[Thoughts.attachmentTrackId] = null
                }
                RecommendationEvents.deleteWhere {
                    (RecommendationEvents.targetType.lowerCase() eq "track") and
                        (RecommendationEvents.targetId eq trackId)
                }
                Tracks.deleteWhere { Tracks.id eq trackId }
                DeleteTrackOutcome.Deleted(audio, cover)
            }
            when (outcome) {
                DeleteTrackOutcome.Missing -> {
                    call.respond(HttpStatusCode.NotFound, "Трек не найден")
                    return@delete
                }
                DeleteTrackOutcome.Forbidden -> {
                    call.respond(HttpStatusCode.Forbidden, "Можно удалить только свой трек")
                    return@delete
                }
                is DeleteTrackOutcome.Deleted -> {
                    deleteTrackMediaFiles(outcome.audioStorageKey, outcome.coverStorageKey)
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }

        patch("/tracks/{id}") {
            val uid = call.currentUserId()?.toLong() ?: run {
                call.respond(HttpStatusCode.Unauthorized, "Missing or invalid token")
                return@patch
            }
            val trackId = call.parameters["id"]?.toLongOrNull() ?: run {
                call.respond(HttpStatusCode.BadRequest, "Invalid track id")
                return@patch
            }
            val body = try {
                call.receive<TrackMetadataUpdateReceive>()
            } catch (_: Exception) {
                call.respond(HttpStatusCode.BadRequest, "Invalid JSON")
                return@patch
            }
            val title = body.title?.trim()
            val artist = body.artist?.trim()
            if (title == null && artist == null) {
                call.respond(HttpStatusCode.BadRequest, "Укажите title и/или artist")
                return@patch
            }
            val updated = newSuspendedTransaction {
                val row = Tracks.selectAll().where { Tracks.id eq trackId }.singleOrNull()
                    ?: return@newSuspendedTransaction false
                if (row[Tracks.uploaderUserId] != uid) return@newSuspendedTransaction false
                Tracks.update({ Tracks.id eq trackId }) {
                    if (title != null && title.isNotEmpty()) {
                        it[Tracks.title] = title
                    }
                    if (artist != null) {
                        it[Tracks.artists] = parseArtistsField(artist)
                    }
                }
                true
            }
            when {
                !updated -> {
                    val exists = newSuspendedTransaction {
                        Tracks.selectAll().where { Tracks.id eq trackId }.any()
                    }
                    if (!exists) {
                        call.respond(HttpStatusCode.NotFound, "Трек не найден")
                    } else {
                        call.respond(HttpStatusCode.Forbidden, "Можно менять только свой трек")
                    }
                }
                else -> call.respond(HttpStatusCode.OK, mapOf("status" to "ok"))
            }
        }

        put("/tracks/{id}/genres") {
            val uid = call.currentUserId()?.toLong() ?: run {
                call.respond(HttpStatusCode.Unauthorized, "Missing or invalid token")
                return@put
            }
            val trackId = call.parameters["id"]?.toLongOrNull() ?: run {
                call.respond(HttpStatusCode.BadRequest, "Invalid track id")
                return@put
            }
            val body = try {
                call.receive<TrackGenresPutReceive>()
            } catch (_: Exception) {
                call.respond(HttpStatusCode.BadRequest, "Invalid JSON")
                return@put
            }
            val owner = newSuspendedTransaction {
                Tracks.selectAll().where { Tracks.id eq trackId }.singleOrNull()?.let { it[Tracks.uploaderUserId] }
            }
            when {
                owner == null -> {
                    call.respond(HttpStatusCode.NotFound, "Трек не найден")
                    return@put
                }
                owner != uid -> {
                    call.respond(HttpStatusCode.Forbidden, "Можно менять жанры только своего трека")
                    return@put
                }
            }
            TrackGenreService.replaceTrackGenres(
                trackId = trackId,
                slugs = body.genreSlugs,
                source = "uploader",
                normalizeWeights = body.normalizeWeights,
            )
            call.respond(HttpStatusCode.OK)
        }

        get("/tracks/{id}/cover") {
            val trackId = call.parameters["id"]?.toLongOrNull() ?: throw BadRequestException("Invalid ID")

            val row = newSuspendedTransaction {
                Tracks.selectAll().where { Tracks.id eq trackId }.singleOrNull()
            } ?: run {
                call.respond(HttpStatusCode.NotFound)
                return@get
            }

            val audioKey = row[Tracks.audioStorageKey]
            var coverKey = row[Tracks.coverStorageKey]

            var bytes = readTrackCoverBytes(audioKey, coverKey)
            if (bytes == null && coverKey.isNullOrBlank()) {
                val audioFile = audioFileForTrack(audioKey)
                if (audioFile != null && audioFile.isFile) {
                    val persisted = withContext(Dispatchers.IO) {
                        persistEmbeddedCoverFromMp3File(
                            audioFile,
                            trackId,
                            uploadMaxBytes(),
                        )
                    }
                    if (persisted != null) {
                        coverKey = persisted
                        newSuspendedTransaction {
                            Tracks.update({ Tracks.id eq trackId }) {
                                it[Tracks.coverStorageKey] = persisted
                                it[Tracks.updatedAt] = OffsetDateTime.now()
                            }
                        }
                        bytes = readTrackCoverBytes(audioKey, coverKey)
                    }
                }
            }

            if (bytes != null) {
                call.respondBytes(bytes, ContentType.Image.Any)
            } else {
                call.respond(HttpStatusCode.NotFound)
            }
        }

        get("/tracks/{id}/stream") {
            val trackId = call.parameters["id"]?.toLongOrNull() ?: throw BadRequestException("Invalid ID")

            val audioKey = newSuspendedTransaction {
                Tracks.selectAll().where { Tracks.id eq trackId }
                    .map { it[Tracks.audioStorageKey] }
                    .firstOrNull()
            }

            if (audioKey != null) {
                val file = audioFileForTrack(audioKey)
                if (file != null && file.exists()) {
                    call.respondTrackAudioWithOptionalRange(file)
                } else {
                    call.respond(HttpStatusCode.NotFound)
                }
            } else {
                call.respond(HttpStatusCode.NotFound)
            }
        }
    }
}
