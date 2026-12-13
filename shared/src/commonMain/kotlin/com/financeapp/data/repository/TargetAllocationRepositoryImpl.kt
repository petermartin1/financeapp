package com.financeapp.data.repository

import com.financeapp.db.schema.AssetClassTargets
import com.financeapp.db.schema.RebalanceSettings
import com.financeapp.db.schema.SymbolAssetClasses
import com.financeapp.db.schema.TargetAllocations
import com.financeapp.domain.investments.AssetClass
import com.financeapp.domain.investments.Rebalancing
import com.financeapp.domain.investments.TargetMode
import com.financeapp.domain.repository.TargetAllocationRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

class TargetAllocationRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : TargetAllocationRepository {
    private val changes = MutableStateFlow(0L)

    override fun observeTargets(): Flow<Map<String, Int>> = changes.map {
        transaction(database) {
            TargetAllocations.selectAll().associate { it[TargetAllocations.symbol] to it[TargetAllocations.targetBasisPoints] }
        }
    }.flowOn(ioDispatcher)

    override suspend fun setTarget(symbol: String, basisPoints: Int?) {
        val key = symbol.trim().uppercase()
        require(key.isNotEmpty()) { "A target needs a symbol" }
        require(basisPoints == null || basisPoints in 0..Rebalancing.FULL_BASIS_POINTS) {
            "A target must be between 0% and 100%"
        }
        withContext(ioDispatcher) {
            transaction(database) {
                if (basisPoints == null) {
                    TargetAllocations.deleteWhere { TargetAllocations.symbol eq key }
                } else {
                    val updated = TargetAllocations.update({ TargetAllocations.symbol eq key }) {
                        it[targetBasisPoints] = basisPoints
                    }
                    if (updated == 0) {
                        TargetAllocations.insert {
                            it[TargetAllocations.symbol] = key
                            it[targetBasisPoints] = basisPoints
                        }
                    }
                }
            }
        }
        changes.value++
    }

    override fun observeMinTradeCents(): Flow<Long> = changes.map {
        transaction(database) {
            RebalanceSettings.selectAll().where { RebalanceSettings.id eq SETTINGS_ROW }
                .singleOrNull()?.get(RebalanceSettings.minTradeCents) ?: 0L
        }
    }.flowOn(ioDispatcher)

    override suspend fun setMinTradeCents(cents: Long) {
        require(cents >= 0) { "A minimum trade can't be negative" }
        withContext(ioDispatcher) {
            transaction(database) {
                val updated = RebalanceSettings.update({ RebalanceSettings.id eq SETTINGS_ROW }) {
                    it[minTradeCents] = cents
                }
                if (updated == 0) {
                    RebalanceSettings.insert {
                        it[id] = SETTINGS_ROW
                        it[minTradeCents] = cents
                        it[targetMode] = TargetMode.SYMBOL.name
                    }
                }
            }
        }
        changes.value++
    }

    override fun observeTargetMode(): Flow<TargetMode> = changes.map {
        transaction(database) {
            TargetMode.fromStored(
                RebalanceSettings.selectAll().where { RebalanceSettings.id eq SETTINGS_ROW }
                    .singleOrNull()?.get(RebalanceSettings.targetMode)
            )
        }
    }.flowOn(ioDispatcher)

    override suspend fun setTargetMode(mode: TargetMode) {
        withContext(ioDispatcher) {
            transaction(database) {
                val updated = RebalanceSettings.update({ RebalanceSettings.id eq SETTINGS_ROW }) {
                    it[targetMode] = mode.name
                }
                if (updated == 0) {
                    RebalanceSettings.insert {
                        it[id] = SETTINGS_ROW
                        it[minTradeCents] = 0L
                        it[targetMode] = mode.name
                    }
                }
            }
        }
        changes.value++
    }

    override fun observeClassTargets(): Flow<Map<AssetClass, Int>> = changes.map {
        transaction(database) {
            AssetClassTargets.selectAll().mapNotNull { row ->
                AssetClass.fromStored(row[AssetClassTargets.assetClass])?.let { it to row[AssetClassTargets.targetBasisPoints] }
            }.toMap()
        }
    }.flowOn(ioDispatcher)

    override suspend fun setClassTarget(assetClass: AssetClass, basisPoints: Int?) {
        require(basisPoints == null || basisPoints in 0..Rebalancing.FULL_BASIS_POINTS) {
            "A target must be between 0% and 100%"
        }
        val key = assetClass.name
        withContext(ioDispatcher) {
            transaction(database) {
                if (basisPoints == null) {
                    AssetClassTargets.deleteWhere { AssetClassTargets.assetClass eq key }
                } else {
                    val updated = AssetClassTargets.update({ AssetClassTargets.assetClass eq key }) {
                        it[targetBasisPoints] = basisPoints
                    }
                    if (updated == 0) {
                        AssetClassTargets.insert {
                            it[AssetClassTargets.assetClass] = key
                            it[targetBasisPoints] = basisPoints
                        }
                    }
                }
            }
        }
        changes.value++
    }

    override fun observeAssetClasses(): Flow<Map<String, AssetClass>> = changes.map {
        transaction(database) {
            SymbolAssetClasses.selectAll().mapNotNull { row ->
                AssetClass.fromStored(row[SymbolAssetClasses.assetClass])?.let { row[SymbolAssetClasses.symbol] to it }
            }.toMap()
        }
    }.flowOn(ioDispatcher)

    override suspend fun setAssetClass(symbol: String, assetClass: AssetClass?) {
        val key = symbol.trim().uppercase()
        require(key.isNotEmpty()) { "An asset class needs a symbol" }
        withContext(ioDispatcher) {
            transaction(database) {
                if (assetClass == null) {
                    SymbolAssetClasses.deleteWhere { SymbolAssetClasses.symbol eq key }
                } else {
                    val updated = SymbolAssetClasses.update({ SymbolAssetClasses.symbol eq key }) {
                        it[SymbolAssetClasses.assetClass] = assetClass.name
                    }
                    if (updated == 0) {
                        SymbolAssetClasses.insert {
                            it[SymbolAssetClasses.symbol] = key
                            it[SymbolAssetClasses.assetClass] = assetClass.name
                        }
                    }
                }
            }
        }
        changes.value++
    }

    private companion object {
        const val SETTINGS_ROW = 1
    }
}
