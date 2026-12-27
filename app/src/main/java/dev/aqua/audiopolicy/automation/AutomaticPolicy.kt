package dev.aqua.audiopolicy.automation

import dev.aqua.audiopolicy.ForceUse
import dev.aqua.audiopolicy.data.OverrideController
import dev.aqua.audiopolicy.data.OverrideOwner
import dev.aqua.audiopolicy.data.PolicySnapshot

/** One reconciliation reads reality before deciding and never takes ownership from manual ON. */
class AutomaticPolicy(private val controller: OverrideController,
    private val elapsed: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val recoveries = ArrayDeque<Long>()
    private fun reserveRecovery() {
        val now = elapsed()
        while (recoveries.firstOrNull()?.let { now - it >= 60_000 } == true) recoveries.removeFirst()
        check(recoveries.size < 3) { "外部変更からの自動再適用が60秒間で3回に達しました。競合を避けるため停止しています。アプリで確認してください。" }
        recoveries.addLast(now) // Bound attempts, including failed writes; reconnect does not reset this budget.
    }
    suspend fun reconcile(targetActive: Boolean, canApply: () -> Boolean = { true }, canRelease: suspend () -> Boolean = { true }): PolicySnapshot {
        val actual = controller.read()
        check(!actual.record.restoreRequested) { "明示的な復元要求が未完了です。アプリで確認してください。" }
        check(ForceUse.supported(actual.current)) { "想定外の現在値です。自動切替を停止しています。" }
        check(!actual.record.overrideActive || actual.canRestore) { "復元情報が不正です。自動切替を停止しています。" }
        if (!targetActive) return controller.releaseAutomatic(canRelease)
        check(!actual.record.changePending) { "前回の変更が未確認です。自動切替を停止しています。復元してください。" }
        if (actual.record.overrideActive && actual.current != ForceUse.NONE) {
            check(actual.record.owner == OverrideOwner.AUTOMATIC && actual.current == actual.record.originalForceUse) {
                "保存状態と実際の値が一致しません。自動切替を一時停止しました。"
            }
            reserveRecovery()
            // Retain the original record until the normal pending/read-back/commit
            // transaction succeeds. Never clear the backup before reapplication.
            return controller.enable(OverrideOwner.AUTOMATIC, recoverAutomatic = true, canApply = canApply)
        }
        return if (actual.enabled) actual else controller.enable(OverrideOwner.AUTOMATIC, canApply = canApply)
    }
    suspend fun setManual(enabled: Boolean, targetActive: Boolean, canApply: () -> Boolean = { true }): PolicySnapshot = when {
        enabled -> controller.enable(OverrideOwner.MANUAL, canApply = canApply)
        targetActive -> controller.enable(OverrideOwner.AUTOMATIC, transferManual = true, canApply = canApply)
        else -> controller.restore()
    }
}
