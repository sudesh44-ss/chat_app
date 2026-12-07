package com.nexa.app.core.group.nexa

/** A split-bill card shared inside a group. All money is in the minor unit (paise). */
data class SplitExpense(
    val expenseId: String,
    val description: String,
    val payerNxId: String,
    val amountMinor: Long,
    val participantNxIds: List<String>,
    val createdAtEpochMs: Long = 0L
)

data class ExpenseShare(val nxId: String, val shareMinor: Long)

/** Positive amounts move from [fromNxId] to [toNxId]. */
data class SettlementTransfer(val fromNxId: String, val toNxId: String, val amountMinor: Long)

/**
 * Locally computed E2EE expense ledger. The server never sees amounts: members exchange
 * `PACKET_GROUP_EXPENSE_SETTLE` facts and every device derives the same balances.
 */
class GroupExpenseLedger {

    companion object {
        const val PACKET_GROUP_EXPENSE_SETTLE = "PACKET_GROUP_EXPENSE_SETTLE"
    }

    private val expenses = LinkedHashMap<String, SplitExpense>()
    private val paidMembers = HashMap<String, MutableSet<String>>()

    fun addExpense(expense: SplitExpense): Boolean {
        require(expense.expenseId.isNotBlank()) { "expenseId is required" }
        require(expense.amountMinor > 0) { "amount must be positive" }
        require(expense.participantNxIds.isNotEmpty()) { "at least one participant is required" }
        require(expense.participantNxIds.all { it.isNotBlank() }) { "participant ids must not be blank" }
        require(expense.participantNxIds.distinct().size == expense.participantNxIds.size) {
            "duplicate participants are not allowed"
        }
        require(expense.payerNxId.isNotBlank()) { "payer is required" }
        expenses[expense.expenseId] = expense
        paidMembers.getOrPut(expense.expenseId) { mutableSetOf() }
        return true
    }

    fun expense(expenseId: String): SplitExpense? = expenses[expenseId]

    fun totalMinor(): Long = expenses.values.sumOf { it.amountMinor }

    /**
     * Equal split with deterministic remainder distribution: the first `amount % n`
     * participants (sorted by NX id) pay one extra minor unit.
     */
    fun shares(expense: SplitExpense): List<ExpenseShare> {
        val participants = expense.participantNxIds.sorted()
        val count = participants.size
        val base = expense.amountMinor / count
        val remainder = (expense.amountMinor % count).toInt()
        return participants.mapIndexed { index, nxId ->
            ExpenseShare(nxId, base + if (index < remainder) 1L else 0L)
        }
    }

    fun markPaid(expenseId: String, nxId: String, paid: Boolean = true): Boolean {
        val expense = expenses[expenseId] ?: return false
        if (nxId !in expense.participantNxIds) return false
        val paidSet = paidMembers.getOrPut(expenseId) { mutableSetOf() }
        return if (paid) paidSet.add(nxId) else paidSet.remove(nxId)
    }

    fun isPaidBy(expenseId: String, nxId: String): Boolean =
        paidMembers[expenseId]?.contains(nxId) == true

    fun isFullyPaid(expenseId: String): Boolean {
        val expense = expenses[expenseId] ?: return false
        val paid = paidMembers[expenseId] ?: return false
        // The payer's own share is not a debt to themselves and needs no "Paid" tap.
        return expense.participantNxIds
            .filter { it != expense.payerNxId }
            .all { it in paid }
    }

    /** Net position per member. Positive = should receive, negative = should pay. */
    fun balances(): Map<String, Long> {
        val balances = LinkedHashMap<String, Long>()
        for (expense in expenses.values) {
            balances[expense.payerNxId] = (balances[expense.payerNxId] ?: 0L) + expense.amountMinor
            val shareByMember = shares(expense).associate { it.nxId to it.shareMinor }
            for ((nxId, share) in shareByMember) {
                balances[nxId] = (balances[nxId] ?: 0L) - share
            }
            // Shares already paid directly to the payer stop being outstanding debt.
            val paid = paidMembers[expense.expenseId] ?: continue
            for (nxId in paid) {
                if (nxId == expense.payerNxId) continue
                val share = shareByMember[nxId] ?: continue
                balances[nxId] = (balances[nxId] ?: 0L) + share
                balances[expense.payerNxId] = (balances[expense.payerNxId] ?: 0L) - share
            }
        }
        return balances.filterValues { it != 0L }
    }

    /** Greedy minimum-transfer settlement derived purely on-device. */
    fun settlement(): List<SettlementTransfer> {
        val debtors = ArrayDeque<Pair<String, Long>>()
        val creditors = ArrayDeque<Pair<String, Long>>()
        balances().entries
            .sortedBy { it.key }
            .forEach { (nxId, net) ->
                if (net < 0) debtors.addLast(nxId to -net) else creditors.addLast(nxId to net)
            }

        val transfers = mutableListOf<SettlementTransfer>()
        while (debtors.isNotEmpty() && creditors.isNotEmpty()) {
            val (debtor, debt) = debtors.removeFirst()
            val (creditor, credit) = creditors.removeFirst()
            val amount = minOf(debt, credit)
            transfers += SettlementTransfer(debtor, creditor, amount)
            if (debt > amount) debtors.addFirst(debtor to (debt - amount))
            if (credit > amount) creditors.addFirst(creditor to (credit - amount))
        }
        return transfers
    }

    fun reset() {
        expenses.clear()
        paidMembers.clear()
    }
}
