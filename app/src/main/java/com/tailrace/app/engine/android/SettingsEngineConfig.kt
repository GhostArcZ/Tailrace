package com.tailrace.app.engine.android

import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.engine.EngineConfig
import com.tailrace.app.engine.PowerRules
import com.tailrace.app.engine.TimeSource
import com.tailrace.app.engine.withLimitOfTheHour
import com.tailrace.app.domain.model.TimeWindow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject

class SettingsEngineConfig @Inject constructor(settings: SettingsRepository, time: TimeSource) : EngineConfig {
    override val maxSimultaneous: Flow<Int> = settings.settings.map { it.maxSimultaneous }.distinctUntilChanged()
    override val speedLimit: Flow<Long> = settings.settings.withLimitOfTheHour(time).map { it.speedLimit }.distinctUntilChanged()
    override val powerRules: Flow<PowerRules> = settings.settings.map { PowerRules(it.chargingOnly, it.minBatteryPercent) }.distinctUntilChanged()
    override val downloadHours: Flow<TimeWindow?> = settings.settings.map { it.downloadHours }.distinctUntilChanged()
    override val torrentVpnOnly: Flow<Boolean> = settings.settings.map { it.torrentVpnOnly }.distinctUntilChanged()
    override val seedGoal: Flow<com.tailrace.app.domain.model.SeedGoal> = settings.settings.map { it.seedGoal }.distinctUntilChanged()
}
