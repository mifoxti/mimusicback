package com.example.features.charts

import com.example.database.ListenEvents
import com.example.database.Tracks
import com.example.utils.coverBase64ForApiList
import com.example.utils.currentUserId
import com.example.utils.artistsDisplay
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction
import java.time.LocalDate
import java.time.ZoneId

fun Application.configureChartsRouting() {
    routing {
        get("/charts/tracks") {
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 50) ?: 20
            val sort = call.request.queryParameters["sort"]?.lowercase() ?: "today"
            val uid = call.currentUserId()?.toLong()
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)

            val (countsTotal, countsToday) = newSuspendedTransaction {
                val rows = ListenEvents.selectAll().toList()
                val total = rows
                    .groupingBy { it[ListenEvents.trackId] }
                    .eachCount()
                val todayCounts = rows
                    .filter { row ->
                        val started = row[ListenEvents.startedAt] ?: return@filter false
                        started.atZoneSameInstant(zone).toLocalDate() == today
                    }
                    .groupingBy { it[ListenEvents.trackId] }
                    .eachCount()
                total to todayCounts
            }

            val merged = linkedMapOf<Long, Pair<Int, Int>>()

            if (countsTotal.isEmpty()) {
                newSuspendedTransaction {
                    Tracks.selectAll()
                        .orderBy(Tracks.id, SortOrder.DESC)
                        .limit(limit)
                        .forEach { row -> merged[row[Tracks.id]] = 0 to 0 }
                }
            } else {
                countsToday.entries
                    .sortedByDescending { it.value }
                    .take(limit * 2)
                    .forEach { (tid, todayC) ->
                        merged[tid] = todayC to (countsTotal[tid] ?: 0)
                    }
                if (merged.size < limit) {
                    countsTotal.entries
                        .sortedByDescending { it.value }
                        .forEach { (tid, totalC) ->
                            if (!merged.containsKey(tid)) {
                                merged[tid] = (countsToday[tid] ?: 0) to totalC
                            }
                        }
                }
            }

            if (uid != null) {
                val mine = newSuspendedTransaction {
                    Tracks.selectAll()
                        .where { Tracks.uploaderUserId eq uid }
                        .orderBy(Tracks.id, SortOrder.DESC)
                        .map { it[Tracks.id] }
                }
                for (tid in mine) {
                    if (!merged.containsKey(tid)) {
                        merged[tid] = (countsToday[tid] ?: 0) to (countsTotal[tid] ?: 0)
                    }
                }
            }

            val top = merged.entries
                .sortedWith(
                    if (sort == "total") {
                        compareByDescending<Map.Entry<Long, Pair<Int, Int>>> { it.value.second }
                            .thenByDescending { it.value.first }
                            .thenByDescending { it.key }
                    } else {
                        compareByDescending<Map.Entry<Long, Pair<Int, Int>>> { it.value.first }
                            .thenByDescending { it.value.second }
                            .thenByDescending { it.key }
                    },
                )
                .take(limit)

            if (top.isEmpty()) {
                call.respond(emptyList<ChartTrackRemote>())
                return@get
            }

            val trackIds = top.map { it.key }
            val rowsById = newSuspendedTransaction {
                Tracks.selectAll().where { Tracks.id inList trackIds }
                    .associateBy { it[Tracks.id] }
            }

            val out = top.mapIndexed { index, (tid, counts) ->
                val (todayC, totalC) = counts
                val row = rowsById[tid] ?: return@mapIndexed null
                ChartTrackRemote(
                    rank = index + 1,
                    trackId = tid.toInt(),
                    title = row[Tracks.title],
                    artist = row[Tracks.artists].artistsDisplay().ifBlank { null },
                    playCount = totalC,
                    playCountToday = todayC,
                    cover = coverBase64ForApiList(row[Tracks.audioStorageKey], row[Tracks.coverStorageKey]),
                    isNew = todayC > 0 && todayC <= 2,
                )
            }.filterNotNull()

            call.respond(out)
        }
    }
}
