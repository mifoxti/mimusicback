package com.example.database

import org.jetbrains.exposed.sql.ColumnType
import org.jetbrains.exposed.sql.statements.api.PreparedStatementApi
import org.postgresql.util.PGobject

/** PostgreSQL JSONB, в Kotlin — JSON-строка. */
class JsonbTextColumnType : ColumnType<String>() {
    override fun sqlType(): String = "JSONB"

    override fun valueFromDB(value: Any): String = when (value) {
        is PGobject -> value.value.orEmpty()
        else -> value.toString()
    }

    override fun notNullValueToDB(value: String): Any =
        PGobject().apply {
            type = "jsonb"
            this.value = value
        }

    override fun setParameter(stmt: PreparedStatementApi, index: Int, value: Any?) {
        if (value == null) {
            stmt.setNull(index, this)
            return
        }
        val pg = when (value) {
            is PGobject -> value
            is String -> PGobject().apply {
                type = "jsonb"
                this.value = value
            }
            else -> PGobject().apply {
                type = "jsonb"
                this.value = value.toString()
            }
        }
        stmt.set(index, pg)
    }
}
