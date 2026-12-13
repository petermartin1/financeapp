package com.financeapp.data.repository

import com.financeapp.db.schema.RebalanceSettings
import com.financeapp.db.schema.TargetAllocations
import com.financeapp.domain.investments.Rebalancing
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
