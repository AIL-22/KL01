package com.thesystem.ai.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "tasks", indices = [Index("status"), Index("dueAt"), Index("goalId")])
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "",
    val description: String = "",
    val dueAt: Long? = null,
    val priority: Int = 3,               // 1..5 importance
    val status: String = "TODO",         // TODO | DONE
    val category: String = "",
    val estimatedMinutes: Int = 0,
    val completedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val goalId: Long? = null,
    val dependsOnTaskId: Long? = null
)

@Entity(tableName = "goals")
data class GoalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "",
    val description: String = "",
    val targetDate: Long? = null,
    val progress: Int = 0,               // 0..100
    val status: String = "ACTIVE",       // ACTIVE | DONE
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "habits")
data class HabitEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String = "",
    val description: String = "",
    val frequency: String = "DAILY",     // DAILY | WEEKLY
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "habit_records",
    foreignKeys = [ForeignKey(HabitEntity::class, ["id"], ["habitId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["habitId", "date"], unique = true)]
)
data class HabitRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val habitId: Long = 0,
    val date: String = "",               // yyyy-MM-dd
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "study_subjects")
data class StudySubjectEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String = "",
    val deadline: Long? = null,
    val priority: Int = 3,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "study_chapters",
    foreignKeys = [ForeignKey(StudySubjectEntity::class, ["id"], ["subjectId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("subjectId")]
)
data class StudyChapterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val subjectId: Long = 0,
    val title: String = "",
    val done: Boolean = false,
    val orderIndex: Int = 0
)

@Entity(
    tableName = "study_plans",
    foreignKeys = [ForeignKey(StudySubjectEntity::class, ["id"], ["subjectId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("subjectId")]
)
data class StudyPlanEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val subjectId: Long = 0,
    val title: String = "",
    val startDate: Long = System.currentTimeMillis(),
    val endDate: Long? = null,
    val minutesPerSession: Int = 45,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "study_sessions",
    foreignKeys = [ForeignKey(StudySubjectEntity::class, ["id"], ["subjectId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("subjectId"), Index("scheduledAt")]
)
data class StudySessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val subjectId: Long = 0,
    val chapterId: Long? = null,
    val planId: Long? = null,
    val plannedMinutes: Int = 45,
    val completedMinutes: Int = 0,
    val scheduledAt: Long = System.currentTimeMillis(),
    val done: Boolean = false
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "messages",
    foreignKeys = [ForeignKey(ConversationEntity::class, ["id"], ["conversationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("conversationId"), Index("status")]
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long = 0,
    val role: String = "user",           // user | model
    val text: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val status: String = "DONE",         // DONE | PENDING_AI | ERROR
    val errorKind: String? = null,
    val attachmentNames: String? = null
)

@Entity(tableName = "memories")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val content: String = "",
    val tag: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/** FTS4 index over memories (Room keeps it in sync automatically). */
@Fts4(contentEntity = MemoryEntity::class)
@Entity(tableName = "memory_fts")
data class MemoryFts(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Long = 0,
    val content: String = "",
    val tag: String = ""
)

@Entity(tableName = "reminders", indices = [Index("triggerAt")])
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "",
    val triggerAt: Long = 0,
    val repeatDaily: Boolean = false,
    val active: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "reports")
data class ReportEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String = "DAILY",          // DAILY | WEEKLY
    val content: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "attachments", indices = [Index("conversationId"), Index("messageId")])
data class AttachmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val messageId: Long? = null,         // null while it is only a draft
    val conversationId: Long = 0,
    val name: String = "",
    val mime: String = "",
    val sizeBytes: Long = 0,
    val path: String = "",               // private app storage
    val extractedText: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "api_keys")
data class ApiKeyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String = "",
    val enabled: Boolean = true,
    val priority: Int = 0,               // lower = tried first
    val isDefault: Boolean = false,
    val status: String = "UNKNOWN",      // UNKNOWN | OK | INVALID | RATE_LIMITED | QUOTA | NETWORK | ERROR
    val lastCheckedAt: Long? = null,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis()
    // The secret itself is NOT stored here; see security/KeyVault.kt
)

@Entity(tableName = "website_monitors")
data class WebsiteMonitorEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String = "",
    val intervalMinutes: Int = 360,
    val etag: String? = null,
    val lastModified: String? = null,
    val lastHash: String? = null,
    val lastCheckedAt: Long? = null,
    val lastChangedAt: Long? = null,
    val lastStatus: String = "NEW",      // NEW | UNCHANGED | CHANGED | BLOCKED | ERROR
    val active: Boolean = true
)

@Entity(tableName = "agent_actions", indices = [Index("conversationId"), Index("status")])
data class AgentActionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long = 0,
    val toolName: String = "",
    val argsJson: String = "{}",
    val summary: String = "",
    val status: String = "PENDING",      // PENDING | DONE | REJECTED | FAILED
    val resultText: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)
