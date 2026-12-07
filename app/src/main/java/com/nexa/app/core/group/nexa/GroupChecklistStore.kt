package com.nexa.app.core.group.nexa

/** One task inside a collaborative, E2EE group checklist card. */
data class GroupChecklistTask(
    val taskId: String,
    val text: String,
    val createdByNxId: String,
    val claimedByNxId: String? = null,
    val done: Boolean = false,
    val revision: Long = 1L,
    val updatedByNxId: String = createdByNxId
)

data class GroupChecklist(
    val checklistId: String,
    val title: String,
    val tasks: List<GroupChecklistTask> = emptyList()
)

/**
 * On-device collaborative checklist state. Concurrent updates are merged with a
 * deterministic `(revision, updatedByNxId)` ordering so every member converges to the
 * same board after `PACKET_GROUP_TASK_TOGGLE` exchange, even while offline.
 */
class GroupChecklistStore {

    companion object {
        const val PACKET_GROUP_TASK_TOGGLE = "PACKET_GROUP_TASK_TOGGLE"
        const val MAX_TASKS = 200
        const val MAX_TASK_LENGTH = 200

        fun merge(local: GroupChecklist, remote: GroupChecklist): GroupChecklist {
            val byId = LinkedHashMap<String, GroupChecklistTask>()
            local.tasks.forEach { byId[it.taskId] = it }
            remote.tasks.forEach { remoteTask ->
                val current = byId[remoteTask.taskId]
                byId[remoteTask.taskId] = if (current == null) remoteTask else pickWinner(current, remoteTask)
            }
            return local.copy(tasks = byId.values.toList())
        }

        private fun pickWinner(a: GroupChecklistTask, b: GroupChecklistTask): GroupChecklistTask {
            if (b.revision != a.revision) return if (b.revision > a.revision) b else a
            val byActor = b.updatedByNxId.compareTo(a.updatedByNxId)
            if (byActor != 0) return if (byActor > 0) b else a
            // Same actor / same revision: never un-check a task that another replica
            // already completed; keep the most advanced state.
            return if (b.done && !a.done) b else if (a.done && !b.done) a else {
                if (b.claimedByNxId != null && a.claimedByNxId == null) b else a
            }
        }
    }

    private val checklists = LinkedHashMap<String, GroupChecklist>()

    fun get(checklistId: String): GroupChecklist? = checklists[checklistId]

    fun create(checklistId: String, title: String): GroupChecklist {
        require(checklistId.isNotBlank()) { "checklistId is required" }
        val normalized = title.trim().ifBlank { "Checklist" }
        val created = GroupChecklist(checklistId, normalized.take(120))
        checklists[checklistId] = created
        return created
    }

    fun addTask(checklistId: String, taskId: String, text: String, actorNxId: String): GroupChecklistTask? {
        val checklist = checklists[checklistId] ?: return null
        if (checklist.tasks.size >= MAX_TASKS) return null
        if (taskId.isBlank() || actorNxId.isBlank()) return null
        val normalized = normalizeText(text) ?: return null
        if (checklist.tasks.any { it.taskId == taskId }) return null
        val task = GroupChecklistTask(
            taskId = taskId,
            text = normalized,
            createdByNxId = actorNxId
        )
        checklists[checklistId] = checklist.copy(tasks = checklist.tasks + task)
        return task
    }

    fun claimTask(checklistId: String, taskId: String, actorNxId: String): Boolean {
        val checklist = checklists[checklistId] ?: return false
        if (actorNxId.isBlank()) return false
        val task = checklist.tasks.firstOrNull { it.taskId == taskId } ?: return false
        if (task.done) return false
        val updated = task.copy(
            claimedByNxId = actorNxId,
            revision = task.revision + 1,
            updatedByNxId = actorNxId
        )
        replaceTask(checklistId, checklist, updated)
        return true
    }

    fun toggleTask(checklistId: String, taskId: String, done: Boolean, actorNxId: String): Boolean {
        val checklist = checklists[checklistId] ?: return false
        if (actorNxId.isBlank()) return false
        val task = checklist.tasks.firstOrNull { it.taskId == taskId } ?: return false
        val updated = task.copy(
            done = done,
            revision = task.revision + 1,
            updatedByNxId = actorNxId
        )
        replaceTask(checklistId, checklist, updated)
        return true
    }

    fun applyRemote(checklistId: String, remote: GroupChecklist): GroupChecklist? {
        val local = checklists[checklistId] ?: return null
        if (remote.checklistId != local.checklistId) return null
        val merged = merge(local, remote)
        checklists[checklistId] = merged
        return merged
    }

    fun replaceAll(checklist: GroupChecklist) {
        checklists[checklist.checklistId] = checklist
    }

    fun progress(checklistId: String): Pair<Int, Int>? {
        val checklist = checklists[checklistId] ?: return null
        return checklist.tasks.count { it.done } to checklist.tasks.size
    }

    private fun replaceTask(checklistId: String, checklist: GroupChecklist, updated: GroupChecklistTask) {
        val tasks = checklist.tasks.map { if (it.taskId == updated.taskId) updated else it }
        checklists[checklistId] = checklist.copy(tasks = tasks)
    }

    private fun normalizeText(raw: String): String? {
        val trimmed = raw.trim().replace(Regex("\\s+"), " ")
        if (trimmed.isEmpty() || trimmed.length > MAX_TASK_LENGTH) return null
        if (trimmed.any(Char::isISOControl)) return null
        return trimmed
    }
}
