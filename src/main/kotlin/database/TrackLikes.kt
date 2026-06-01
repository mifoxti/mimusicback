package com.example.database

import org.jetbrains.exposed.sql.Table

object TrackLikes : Table("track_likes") {
  /** Порядок постановки лайка (INSERT); для сортировки «Любимых». */
  val id = long("id").nullable()
  val userId = long("user_id").references(Users.id)
  val trackId = long("track_id").references(Tracks.id)

  override val primaryKey = PrimaryKey(userId, trackId)
}
