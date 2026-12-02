package com.adaptivetraining.util

import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

fun interface TimeProvider {
    fun nowEpochMillis(): Long
}

fun interface EntryIdGenerator {
    fun nextId(): String
}

class SystemTimeProvider : TimeProvider {
    @OptIn(ExperimentalTime::class)
    override fun nowEpochMillis(): Long = Clock.System.now().toEpochMilliseconds()
}

class RandomEntryIdGenerator : EntryIdGenerator {
    @OptIn(ExperimentalUuidApi::class)
    override fun nextId(): String = "checkin_${Uuid.random()}"
}
