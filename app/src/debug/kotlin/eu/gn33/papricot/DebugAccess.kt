// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import eu.gn33.papricot.core.engine.ipc.RemoteDocumentEngine
import eu.gn33.papricot.core.settings.SettingsRepository
import eu.gn33.papricot.core.storage.DocumentHistory

/**
 * Debug builds only: the app's own objects, for its instrumented tests, which run in its process but get no Hilt code of
 * their own. Tests share the process, so they change the objects the app uses rather than the files behind them.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DebugAccess {
    fun settings(): SettingsRepository

    /** The engine every document opens in, which tests may stop as a crash would. */
    fun engine(): RemoteDocumentEngine

    fun history(): DocumentHistory
}
