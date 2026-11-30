package com.thesystem.ai.domain

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

object Dates {
    val zone: ZoneId get() = ZoneId.systemDefault()

    /** Accepts yyyy-MM-dd, yyyy-MM-ddTHH:mm[:ss] (space allowed) or an offset date-time. */
    fun parse(s: String?, defH: Int = 23, defM: Int = 59): Long? {
        if (s.isNullOrBlank()) return null
        val t = s.trim().replace(' ', 'T')
        return try {
            LocalDateTime.parse(t).atZone(zone).toInstant().toEpochMilli()
        } catch (e: Exception) {
            try {
                LocalDate.parse(t).atTime(defH, defM).atZone(zone).toInstant().toEpochMilli()
            } catch (e2: Exception) {
                try { OffsetDateTime.parse(s.trim()).toInstant().toEpochMilli() } catch (e3: Exception) { null }
            }
        }
    }

    fun iso(ms: Long?): String? = ms?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone).withNano(0).toString() }
    fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    fun today(): LocalDate = LocalDate.now(zone)
    fun startOfDay(d: LocalDate = today()): Long = d.atStartOfDay(zone).toInstant().toEpochMilli()
    fun endOfDay(d: LocalDate = today()): Long = startOfDay(d.plusDays(1)) - 1
    fun localDateOf(utcMillis: Long): LocalDate = Instant.ofEpochMilli(utcMillis).atZone(java.time.ZoneOffset.UTC).toLocalDate()
}
