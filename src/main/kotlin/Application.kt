package com.example

import com.example.config.fileStorageRoot
import com.example.config.getenv
import com.example.config.musicStorageDirectory
import com.example.database.DatabaseFactory
import com.example.database.ensureBootstrapAdminUser
import com.example.database.ensureBootstrapTestInviteKey
import com.example.database.ensureBootstrapUploaderUserId
import com.example.database.ensureGenresSeeded
import com.example.database.ensureListenEventsTable
import com.example.database.ensureRecommendationTables
import com.example.database.ensureSocialGraphTables
import com.example.database.ensureTrackLikesInsertOrder
import com.example.database.ensureTracksModerationColumns
import com.example.database.ensureInviteKeysAdminColumns
import com.example.database.ensureNotificationsBroadcastColumn
import com.example.database.ensurePushDeviceTokensTable
import com.example.features.history.configureListeningHistoryRouting
import com.example.colisten.configureColistenRouting
import com.example.colisten.configureColistenWebSocket
import com.example.features.artist.configureArtistRouting
import com.example.features.friends.configureFriendRouting
import com.example.features.likes.configureLikeRouting
import com.example.features.notifications.configureNotificationRouting
import com.example.features.login.configureLoginRouting
import com.example.features.profile.configureProfileRouting
import com.example.features.loved.configureLovedTracksRouting
import com.example.features.register.configureRegisterRouting
import com.example.features.search.configureSearchRouting
import com.example.features.users.configureUserProfileRouting
import com.example.features.thoughts.configureThoughtsRouting
import com.example.features.tracks.configureTrackRouting
import com.example.features.media.configureFileServingRouting
import com.example.features.upload.configureUploadRouting
import com.example.features.genres.configureGenreRouting
import com.example.features.preferences.configureUserGenrePreferencesRouting
import com.example.features.recommendations.configureRecommendationRouting
import com.example.features.albums.configureAlbumRouting
import com.example.features.charts.configureChartsRouting
import com.example.features.studio.configureStudioStatsRouting
import com.example.features.appupdate.AndroidReleaseService
import com.example.features.admin.configureAdminRouting
import com.example.features.admin.configureAdminOpsRouting
import com.example.features.push.configurePushRouting
import com.example.services.serverStartedAt
import com.example.features.appupdate.configureAppUpdateRouting
import com.example.features.playlists.configurePlaylistRouting
import com.example.services.MusicScanner
import com.example.utils.purgeUnreferencedAvatarFiles
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

fun main() {
    embeddedServer(CIO, port = 8080, host = "0.0.0.0", module = Application::module)
        .start(wait = true)
}

fun Application.module() {
    serverStartedAt = java.time.Instant.now()
    val musicStorageDir = musicStorageDirectory()
    val storageRoot = fileStorageRoot()
    AndroidReleaseService.refresh(this)

    DatabaseFactory.init()
    ensureInviteKeysAdminColumns()
    ensureNotificationsBroadcastColumn()
    ensurePushDeviceTokensTable()
    val scannerUploaderId = ensureBootstrapUploaderUserId()
    ensureBootstrapTestInviteKey()
    ensureBootstrapAdminUser()
    ensureGenresSeeded()
    ensureRecommendationTables()
    ensureListenEventsTable()
    ensureTrackLikesInsertOrder()
    ensureTracksModerationColumns()
    ensureSocialGraphTables()
    purgeUnreferencedAvatarFiles(storageRoot)
    configureSecurity()
    configureHTTP()
    configureSerialization()
    configureRouting()
    configureLikeRouting()
    configureLoginRouting()
    configureRegisterRouting()
    configureProfileRouting()
    configureNotificationRouting()
    configurePushRouting()
    configureUploadRouting()
    configureGenreRouting()
    configureUserGenrePreferencesRouting()
    configureRecommendationRouting()
    configureAlbumRouting()
    configurePlaylistRouting()
    configureTrackRouting()
    configureFileServingRouting()
    configureSearchRouting()
    configureUserProfileRouting()
    configureThoughtsRouting()
    configureListeningHistoryRouting()
    configureChartsRouting()
    configureStudioStatsRouting()
    configureAppUpdateRouting()
    configureAdminRouting()
    configureAdminOpsRouting()
    configureLovedTracksRouting()
    configureArtistRouting()
    configureFriendRouting()
    configureColistenRouting()
    configureColistenWebSocket()

    if (getenv("MUSIC_SCAN_ENABLED")?.equals("false", ignoreCase = true) != true) {
        val musicScanner = MusicScanner(musicStorageDir, scannerUploaderId)
        CoroutineScope(Dispatchers.IO).launch {
            musicScanner.scanAndUpdateDatabase()
            musicScanner.backfillMissingCovers()
            while (true) {
                delay(TimeUnit.MINUTES.toMillis(60))
                musicScanner.scanAndUpdateDatabase()
            }
        }
    } else {
        log.info("MusicScanner disabled (MUSIC_SCAN_ENABLED=false)")
    }
}