package ru.liftzip.orders.data.database

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import ru.liftzip.orders.domain.model.OrderProblem

@Serializable
@Entity(
    tableName = "order_problems",
    foreignKeys = [ForeignKey(entity = OrderEntity::class, parentColumns = ["id"], childColumns = ["orderId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["orderId", "resolvedAt"])],
)
data class OrderProblemEntity(
    @PrimaryKey val id: String,
    val orderId: String,
    val reason: String,
    val comment: String,
    val openedAt: Long,
    val updatedAt: Long,
    val resolvedAt: Long?,
    val resolution: String,
    val revision: Long,
)

data class OrderProblemRow(
    @Embedded val problem: OrderProblemEntity,
    val orderNumber: Long,
    val orderTitle: String,
    val groupNumber: Long,
) {
    fun toDomain(): OrderProblem = OrderProblem(
        problem.id.uuid(), problem.orderId.uuid(), orderNumber, orderTitle, groupNumber,
        problem.reason, problem.comment, problem.openedAt.instant(), problem.updatedAt.instant(),
        problem.resolvedAt?.instant(), problem.resolution, problem.revision,
    )
}

@Dao
interface OrderProblemsDao {
    @Query("""
        SELECT p.*, o.number AS orderNumber, o.counterparty AS orderTitle, g.number AS groupNumber
        FROM order_problems p JOIN orders o ON o.id = p.orderId
        JOIN settlement_groups g ON g.id = o.groupId
        WHERE :orderId IS NULL OR p.orderId = :orderId
        ORDER BY (p.resolvedAt IS NULL) DESC, COALESCE(p.resolvedAt, p.openedAt) DESC, p.id
    """)
    fun observeProblems(orderId: String?): Flow<List<OrderProblemRow>>

    @Query("SELECT DISTINCT orderId FROM order_problems WHERE resolvedAt IS NULL")
    fun observeActiveOrderIds(): Flow<List<String>>

    @Query("SELECT * FROM order_problems WHERE id = :id")
    suspend fun get(id: String): OrderProblemEntity?

    @Query("SELECT * FROM order_problems WHERE orderId = :orderId AND resolvedAt IS NULL LIMIT 1")
    suspend fun activeForOrder(orderId: String): OrderProblemEntity?

    @Query("SELECT * FROM order_problems WHERE orderId = :orderId")
    suspend fun getForOrder(orderId: String): List<OrderProblemEntity>

    @Insert suspend fun insert(problem: OrderProblemEntity)
    @Update suspend fun update(problem: OrderProblemEntity)
}
