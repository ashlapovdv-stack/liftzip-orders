package ru.liftzip.orders.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.liftzip.orders.data.database.OrdersDatabase

@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val databaseName = "migration-orders-test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        OrdersDatabase::class.java,
    )

    @After fun tearDown() {
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(databaseName)
    }

    @Test fun migration1To2KeepsExistingGroup() {
        helper.createDatabase(databaseName, 1).apply {
            execSQL(
                "INSERT INTO settlement_groups " +
                    "(id, number, state, costsConfirmed, createdAt, completedAt, updatedAt, revision) " +
                    "VALUES ('00000000-0000-0000-0000-000000000001', 1, 'FORMING', 0, 1, NULL, 1, 1)",
            )
            close()
        }
        helper.runMigrationsAndValidate(databaseName, 2, true, OrdersDatabase.MIGRATION_1_2).use { db ->
            db.query("SELECT number, state FROM settlement_groups").use { cursor ->
                assertEquals(1, cursor.count)
                cursor.moveToFirst()
                assertEquals(1L, cursor.getLong(0))
                assertEquals("FORMING", cursor.getString(1))
            }
        }
    }
    @Test fun migration2To3PreservesOrderAndAddsEmptyLogistics() {
        helper.createDatabase(databaseName,2).apply {
            execSQL("INSERT INTO settlement_groups VALUES('g',1,'FORMING',0,1,NULL,1,1)")
            execSQL("INSERT INTO products VALUES('p','Товар',NULL,NULL,NULL,'[]',1,1,1)")
            execSQL("INSERT INTO orders VALUES('o',1,'2026-11-11','Денис','g',500000,'old',0,'INCOMPLETE',1,1,1)")
            execSQL("INSERT INTO order_lines VALUES('l','o','p','Товар',NULL,'2',250000,'100','CNY','13.25',1,1,1)")
            execSQL("CREATE UNIQUE INDEX index_settlement_groups_one_forming ON settlement_groups(state) WHERE state='FORMING'")
            close()
        }
        helper.runMigrationsAndValidate(databaseName,3,true,OrdersDatabase.MIGRATION_2_3).use { db ->
            db.query("SELECT receivedPaymentMinor FROM orders WHERE id='o'").use { c -> c.moveToFirst();assertEquals(500000L,c.getLong(0)) }
            db.query("SELECT deliveryWeight FROM order_lines WHERE id='l'").use { c -> c.moveToFirst();assertEquals(true,c.isNull(0)) }
            db.query("SELECT count(*) FROM delivery_payments").use { c -> c.moveToFirst();assertEquals(0,c.getInt(0)) }
        }
    }

    @Test fun migrations3Through6PreserveUnknownFieldsAndInitializeActions() {
        helper.createDatabase(databaseName, 3).apply {
            execSQL("INSERT INTO settlement_groups VALUES('g',1,'CALCULATING',0,1,1,1,1)")
            execSQL("INSERT INTO products VALUES('p','Товар',NULL,NULL,NULL,'[]',1,1,1)")
            execSQL("INSERT INTO orders VALUES('o',1,'2026-11-11','Тест','g',500000,'old',0,'INCOMPLETE',1,1,1)")
            execSQL("INSERT INTO order_lines VALUES('l','o','p','Товар',NULL,'2',250000,NULL,NULL,NULL,1,1,1,NULL,NULL,NULL,NULL)")
            close()
        }
        helper.runMigrationsAndValidate(databaseName, OrdersDatabase.SCHEMA_VERSION, true,
            OrdersDatabase.MIGRATION_3_4, OrdersDatabase.MIGRATION_4_5, OrdersDatabase.MIGRATION_5_6, OrdersDatabase.MIGRATION_6_7, OrdersDatabase.MIGRATION_7_8, OrdersDatabase.MIGRATION_8_9, OrdersDatabase.MIGRATION_9_10, OrdersDatabase.MIGRATION_10_11, OrdersDatabase.MIGRATION_11_12, OrdersDatabase.MIGRATION_12_13, OrdersDatabase.MIGRATION_13_14, OrdersDatabase.MIGRATION_14_15, OrdersDatabase.MIGRATION_15_16, OrdersDatabase.MIGRATION_16_17).use { db ->
            db.query("SELECT receivedPaymentMinor,manualDeliveryPriceMinor,orderRate,withdrawn,transferred,received FROM orders").use { c ->
                c.moveToFirst(); assertEquals(500000L, c.getLong(0))
                assertEquals(true, c.isNull(1)); assertEquals(true, c.isNull(2))
                for (index in 3..5) assertEquals(0, c.getInt(index))
            }
        }
    }

    @Test fun migration5To6KeepsRateAndDoesNotInventCompletedActions() {
        helper.createDatabase(databaseName, 5).apply {
            execSQL("INSERT INTO settlement_groups VALUES('g',1,'CALCULATING',0,1,1,1,1)")
            execSQL("INSERT INTO orders VALUES('o',1,'2026-11-11','Тест','g',0,'old',0,'INCOMPLETE',1,1,1,0,'13.25')")
            execSQL("CREATE UNIQUE INDEX index_settlement_groups_one_forming ON settlement_groups(state) WHERE state='FORMING'")
            close()
        }
        helper.runMigrationsAndValidate(databaseName, OrdersDatabase.SCHEMA_VERSION, true, OrdersDatabase.MIGRATION_5_6, OrdersDatabase.MIGRATION_6_7, OrdersDatabase.MIGRATION_7_8, OrdersDatabase.MIGRATION_8_9, OrdersDatabase.MIGRATION_9_10, OrdersDatabase.MIGRATION_10_11, OrdersDatabase.MIGRATION_11_12, OrdersDatabase.MIGRATION_12_13, OrdersDatabase.MIGRATION_13_14, OrdersDatabase.MIGRATION_14_15, OrdersDatabase.MIGRATION_15_16, OrdersDatabase.MIGRATION_16_17).use { db ->
            db.query("SELECT orderRate,manualDeliveryPriceMinor,withdrawn,transferred,received FROM orders").use { c ->
                c.moveToFirst(); assertEquals("13.25", c.getString(0)); assertEquals(0L, c.getLong(1))
                for (index in 2..4) assertEquals(0, c.getInt(index))
            }
        }
    }


    @Test fun migration16To17PreservesReceiptsAndControlRegister() {
        helper.createDatabase(databaseName, 6).apply {
            val previousMigrations = listOf(OrdersDatabase.MIGRATION_6_7, OrdersDatabase.MIGRATION_7_8,
                OrdersDatabase.MIGRATION_8_9, OrdersDatabase.MIGRATION_9_10, OrdersDatabase.MIGRATION_10_11,
                OrdersDatabase.MIGRATION_11_12, OrdersDatabase.MIGRATION_12_13, OrdersDatabase.MIGRATION_13_14)
            previousMigrations.forEach { it.migrate(this) }
            execSQL("INSERT INTO settlement_groups VALUES('g',1,'IN_DELIVERY',0,1,1,1,1)")
            execSQL("INSERT INTO products VALUES('p','Товар',NULL,NULL,NULL,'[]',1,1,1)")
            execSQL("INSERT INTO orders(id,number,date,counterparty,groupId,receivedPaymentMinor,costsConfirmed,calculationState,createdAt,updatedAt,revision,withdrawn,transferred,received,paid,comment) VALUES('received',1,'2026-11-11','Тест','g',500000,0,'INCOMPLETE',1,1,1,1,1,1,1,'')")
            execSQL("INSERT INTO orders(id,number,date,counterparty,groupId,receivedPaymentMinor,costsConfirmed,calculationState,createdAt,updatedAt,revision,withdrawn,transferred,received,paid,comment) VALUES('waiting',2,'2026-11-11','Тест','g',100000,0,'INCOMPLETE',1,1,1,1,1,0,1,'')")
            execSQL("INSERT INTO order_lines(id,orderId,productId,productNameSnapshot,quantity,createdAt,updatedAt,revision) VALUES('known','received','p','Товар','5.25',1,1,1),('unknown','received','p','Без количества',NULL,1,1,1),('waiting-line','waiting','p','Ожидается','2',1,1,1)")
            execSQL("INSERT INTO order_line_images VALUES('img','known',0,X'0102')")
            OrdersDatabase.MIGRATION_14_15.migrate(this)
            execSQL("UPDATE order_lines SET receivedQuantity='1' WHERE id='waiting-line'")
            OrdersDatabase.MIGRATION_15_16.migrate(this)
            execSQL("INSERT INTO order_problems(id,orderId,reason,comment,openedAt,updatedAt,resolvedAt,resolution,revision) VALUES('problem','received','Возврат','',2,2,NULL,'',1)")
            version = 16
            close()
        }
        helper.runMigrationsAndValidate(databaseName, OrdersDatabase.SCHEMA_VERSION, true, OrdersDatabase.MIGRATION_16_17).use { db ->
            db.query("SELECT count(*) FROM order_problems").use { c ->
                assertEquals(true, c.moveToFirst()); assertEquals(1, c.getInt(0))
            }
            db.query("SELECT carriedForward FROM orders ORDER BY number").use { c ->
                assertEquals(true, c.moveToNext()); assertEquals(0, c.getInt(0))
                assertEquals(true, c.moveToNext()); assertEquals(0, c.getInt(0))
                assertEquals(false, c.moveToNext())
            }
            db.query("SELECT reason,resolvedAt FROM order_problems WHERE orderId='received'").use { c ->
                assertEquals(true, c.moveToFirst()); assertEquals("Возврат", c.getString(0)); assertEquals(true, c.isNull(1))
            }
            db.query("SELECT id,receivedQuantity,receiptComplete FROM order_lines ORDER BY id").use { c ->
                assertEquals(true, c.moveToNext()); assertEquals("known", c.getString(0)); assertEquals("5.25", c.getString(1)); assertEquals(1, c.getInt(2))
                assertEquals(true, c.moveToNext()); assertEquals("unknown", c.getString(0)); assertEquals(true, c.isNull(1)); assertEquals(1, c.getInt(2))
                assertEquals(true, c.moveToNext()); assertEquals("waiting-line", c.getString(0)); assertEquals("1", c.getString(1)); assertEquals(0, c.getInt(2))
                assertEquals(false, c.moveToNext())
            }
            db.query("SELECT receivedPaymentMinor,received,paid FROM orders WHERE id='received'").use { c ->
                assertEquals(true, c.moveToFirst()); assertEquals(500000L, c.getLong(0)); assertEquals(1, c.getInt(1)); assertEquals(1, c.getInt(2))
            }
            db.query("SELECT hex(jpeg) FROM order_line_images WHERE id='img'").use { c ->
                assertEquals(true, c.moveToFirst()); assertEquals("0102", c.getString(0))
            }
        }
    }

    @Test fun migration6ToCurrentPreservesExistingOrdersAndPriceHistory() {
        helper.createDatabase(databaseName, 6).apply {
            execSQL("INSERT INTO settlement_groups VALUES('g',1,'CALCULATING',0,1,1,1,1)")
            execSQL("INSERT INTO products VALUES('p','Товар',NULL,NULL,NULL,'[]',1,1,1)")
            execSQL("INSERT INTO orders(id,number,date,counterparty,groupId,receivedPaymentMinor,comment,costsConfirmed,calculationState,createdAt,updatedAt,revision,manualDeliveryPriceMinor,orderRate,withdrawn,transferred,received) VALUES('o',1,'2026-11-11','Тест','g',500000,'old',0,'INCOMPLETE',1,1,1,NULL,'13.25',0,0,0)")
            execSQL("INSERT INTO order_lines(id,orderId,productId,productNameSnapshot,articleSnapshot,quantity,saleUnitPriceMinor,purchaseUnitPrice,purchaseCurrency,purchaseRate,createdAt,updatedAt,revision,deliveryWeight,deliveryTariff,deliveryRate,deliveryPlanDate) VALUES('l','o','p','Товар',NULL,'2',250000,NULL,NULL,NULL,1,1,1,NULL,NULL,NULL,NULL)")
            execSQL("INSERT INTO price_records(id,productId,sourceLineId,orderId,type,eventAt,price,currency,rate,quantity,preliminary,createdAt,updatedAt,revision) VALUES('r','p','l','o','SALE',1,'2500','RUB','1','2',0,1,1,1)")
            close()
        }
        helper.runMigrationsAndValidate(databaseName, OrdersDatabase.SCHEMA_VERSION, true,
            OrdersDatabase.MIGRATION_6_7, OrdersDatabase.MIGRATION_7_8,
            OrdersDatabase.MIGRATION_8_9, OrdersDatabase.MIGRATION_9_10,
            OrdersDatabase.MIGRATION_10_11, OrdersDatabase.MIGRATION_11_12, OrdersDatabase.MIGRATION_12_13, OrdersDatabase.MIGRATION_13_14, OrdersDatabase.MIGRATION_14_15, OrdersDatabase.MIGRATION_15_16, OrdersDatabase.MIGRATION_16_17).use { db ->
            db.query("SELECT quantity,saleUnitPriceMinor,comment FROM order_lines WHERE id='l'").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals("2", c.getString(0))
                assertEquals(250000L, c.getLong(1))
                assertEquals(true, c.isNull(2))
            }
            db.execSQL("INSERT INTO order_line_images(id,lineId,position,jpeg) VALUES('img','l',0,X'010203')")
            db.query("SELECT hex(jpeg) FROM order_line_images WHERE id='img'").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals("010203", c.getString(0))
            }
            db.query("SELECT price FROM price_records WHERE id='r'").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals("2500", c.getString(0))
            }
            db.execSQL("UPDATE order_lines SET quantity=NULL,saleUnitPriceMinor=NULL WHERE id='l'")
            db.query("SELECT quantity,saleUnitPriceMinor FROM order_lines WHERE id='l'").use { c ->
                assertEquals(true, c.moveToFirst())
                assertEquals(true, c.isNull(0))
                assertEquals(true, c.isNull(1))
            }
        }
    }
}
