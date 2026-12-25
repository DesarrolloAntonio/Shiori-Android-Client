package com.desarrollodroide.data.local.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * One of the app's proto stores.
 *
 * A file that cannot be parsed starts again from the defaults, as the preferences store already did.
 * Without that every read of it threw, and the app closed as it opened. What is lost is a setting, or
 * at worst the session, which asks for a login: the library and the queued changes live elsewhere.
 */
internal fun <T> createProtoDataStore(
    serializer: Serializer<T>,
    scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    produceFile: () -> File,
): DataStore<T> = DataStoreFactory.create(
    serializer = serializer,
    corruptionHandler = ReplaceFileCorruptionHandler { serializer.defaultValue },
    scope = scope,
    produceFile = produceFile,
)
