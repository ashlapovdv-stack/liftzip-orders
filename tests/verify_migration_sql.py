"""Run every supported upgrade on SQLite and compare each step with Room exports."""
from pathlib import Path
import json
import re
import sqlite3

ROOT = Path(__file__).resolve().parents[1]
SCHEMAS = ROOT / 'core/data/schemas/ru.liftzip.orders.data.database.OrdersDatabase'
SOURCE = (ROOT / 'core/data/src/main/kotlin/ru/liftzip/orders/data/database/OrdersDatabase.kt').read_text()
CURRENT = int(re.search(r'const val SCHEMA_VERSION = (\d+)', SOURCE)[1])
assert 'version = OrdersDatabase.SCHEMA_VERSION' in SOURCE, 'Room and backup must use the same version'

def schema(version):
    return json.loads((SCHEMAS / f'{min(version, 6)}.json').read_text())['database']

def create(db, definition):
    for table in definition['entities']:
        db.execute(table['createSql'].replace('${TABLE_NAME}', table['tableName']))
        for index in table['indices']:
            db.execute(index['createSql'].replace('${TABLE_NAME}', table['tableName']))

def migrate(db, start):
    match = re.search(rf'val MIGRATION_{start}_{start + 1}\b(.*?)(?=\n        (?:val MIGRATION_|fun create\())', SOURCE, re.S)
    assert match, f'missing migration {start}->{start + 1}'
    body = match[1]
    loop = re.search(r'listOf\(([^)]+)\)\.forEach', body)
    columns = re.findall(r'"([^"]+)"', loop[1]) if loop else []
    statements = re.findall(r'db.execSQL\("([^"\n]+)"\)', body)
    assert statements, f'no SQL in migration {start}'
    if 'createFormationGuards(db)' in body:
        statements.extend([
            "CREATE TRIGGER IF NOT EXISTS settlement_groups_one_forming_insert BEFORE INSERT ON settlement_groups WHEN NEW.state = 'FORMING' AND EXISTS (SELECT 1 FROM settlement_groups WHERE state = 'FORMING') BEGIN SELECT RAISE(ABORT, 'Only one forming group is allowed'); END",
            "CREATE TRIGGER IF NOT EXISTS settlement_groups_one_forming_update BEFORE UPDATE OF state ON settlement_groups WHEN NEW.state = 'FORMING' AND EXISTS (SELECT 1 FROM settlement_groups WHERE state = 'FORMING' AND id != OLD.id) BEGIN SELECT RAISE(ABORT, 'Only one forming group is allowed'); END",
        ])
    for statement in statements:
        if '$it' in statement:
            assert columns
            for column in columns:
                db.execute(statement.replace('$it', column))
        else:
            db.execute(statement)

def compare(db, version):
    expected = sqlite3.connect(':memory:')
    definition = schema(version)
    create(expected, definition)
    if version >= 7:
        expected.execute('ALTER TABLE order_lines ADD COLUMN productUrl TEXT')
    if version >= 9:
        expected.execute('ALTER TABLE order_lines ADD COLUMN actualWeight TEXT')
    if version >= 10:
        expected.execute('CREATE TABLE order_line_images (id TEXT NOT NULL PRIMARY KEY, lineId TEXT NOT NULL, position INTEGER NOT NULL, jpeg BLOB NOT NULL, FOREIGN KEY(lineId) REFERENCES order_lines(id) ON UPDATE NO ACTION ON DELETE CASCADE)')
        expected.execute('CREATE INDEX index_order_line_images_lineId ON order_line_images(lineId)')
    if version >= 11:
        expected.execute('ALTER TABLE order_lines ADD COLUMN temporaryProductUrl TEXT')
    if version >= 13:
        expected.execute('ALTER TABLE order_lines ADD COLUMN comment TEXT')
    if version >= 14:
        expected.execute('ALTER TABLE orders ADD COLUMN paid INTEGER NOT NULL DEFAULT 0')
    if version >= 15:
        expected.execute("ALTER TABLE order_lines ADD COLUMN receivedQuantity TEXT DEFAULT '0'")
        expected.execute("ALTER TABLE order_lines ADD COLUMN receiptComplete INTEGER NOT NULL DEFAULT 0")
    extra_tables = [{'tableName': 'order_line_images'}] if version >= 10 else []
    if version >= 16:
        expected.execute('CREATE TABLE order_problems (id TEXT NOT NULL PRIMARY KEY, orderId TEXT NOT NULL, reason TEXT NOT NULL, comment TEXT NOT NULL, openedAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, resolvedAt INTEGER, resolution TEXT NOT NULL, revision INTEGER NOT NULL, FOREIGN KEY(orderId) REFERENCES orders(id) ON UPDATE NO ACTION ON DELETE CASCADE)')
        expected.execute('CREATE INDEX index_order_problems_orderId_resolvedAt ON order_problems(orderId, resolvedAt)')
        extra_tables.append({'tableName': 'order_problems'})
    if version >= 17:
        expected.execute('ALTER TABLE orders ADD COLUMN carriedForward INTEGER NOT NULL DEFAULT 0')
    for table in definition['entities'] + extra_tables:
        name = table['tableName']
        for pragma in ('table_info', 'foreign_key_list'):
            actual_rows = db.execute(f'PRAGMA {pragma}("{name}")').fetchall()
            expected_rows = expected.execute(f'PRAGMA {pragma}("{name}")').fetchall()
            if version >= 12 and name == 'order_lines' and pragma == 'table_info':
                expected_rows = [
                    (row[0], row[1], row[2], 0, row[4], row[5])
                    if row[1] in ('quantity', 'saleUnitPriceMinor') else row
                    for row in expected_rows
                ]
            assert actual_rows == expected_rows, (version, name, pragma, actual_rows, expected_rows)
        def indices(conn):
            return sorted((row[1], row[2], tuple(conn.execute(f'PRAGMA index_info("{row[1]}")'))) for row in conn.execute(f'PRAGMA index_list("{name}")') if row[3] != 'pk' and not (row[1] == 'index_settlement_groups_one_forming'))
        assert indices(db) == indices(expected), (version, name, 'indices')
    assert not db.execute('PRAGMA foreign_key_check').fetchall()
    expected.close()

for start in range(1, CURRENT):
    db = sqlite3.connect(':memory:')
    db.execute('PRAGMA foreign_keys=ON')
    create(db, schema(start))
    if start >= 7:
        db.execute('ALTER TABLE order_lines ADD COLUMN productUrl TEXT')
    if start >= 9:
        db.execute('ALTER TABLE order_lines ADD COLUMN actualWeight TEXT')
    if start >= 10:
        db.execute('CREATE TABLE order_line_images (id TEXT NOT NULL PRIMARY KEY, lineId TEXT NOT NULL, position INTEGER NOT NULL, jpeg BLOB NOT NULL, FOREIGN KEY(lineId) REFERENCES order_lines(id) ON UPDATE NO ACTION ON DELETE CASCADE)')
        db.execute('CREATE INDEX index_order_line_images_lineId ON order_line_images(lineId)')
    if start >= 11:
        db.execute('ALTER TABLE order_lines ADD COLUMN temporaryProductUrl TEXT')
    if start >= 8:
        db.executescript("""
            CREATE TRIGGER settlement_groups_one_forming_insert BEFORE INSERT ON settlement_groups
            WHEN NEW.state = 'FORMING' AND EXISTS (SELECT 1 FROM settlement_groups WHERE state = 'FORMING')
            BEGIN SELECT RAISE(ABORT, 'Only one forming group is allowed'); END;
            CREATE TRIGGER settlement_groups_one_forming_update BEFORE UPDATE OF state ON settlement_groups
            WHEN NEW.state = 'FORMING' AND EXISTS (SELECT 1 FROM settlement_groups WHERE state = 'FORMING' AND id != OLD.id)
            BEGIN SELECT RAISE(ABORT, 'Only one forming group is allowed'); END;
        """)
    db.execute("INSERT INTO settlement_groups VALUES('group',1,'CALCULATING',0,1,1,1,1)")
    db.execute("INSERT INTO products VALUES('product','Товар',NULL,NULL,NULL,'[]',1,1,1)")
    db.execute("INSERT INTO orders(id,number,date,counterparty,groupId,receivedPaymentMinor,comment,costsConfirmed,calculationState,createdAt,updatedAt,revision) VALUES('order',1,'2026-11-11','Тест','group',500000,'original',0,'INCOMPLETE',1,1,1)")
    db.execute("INSERT INTO order_lines(id,orderId,productId,productNameSnapshot,articleSnapshot,quantity,saleUnitPriceMinor,purchaseUnitPrice,purchaseCurrency,purchaseRate,createdAt,updatedAt,revision) VALUES('line','order','product','Товар',NULL,'2',250000,'100','CNY','13.25',1,1,1)")
    db.execute("INSERT INTO cost_entries VALUES('legacy-delivery','ORDER','order','DELIVERY','350','RUB','1',1,'2026-11-11','legacy',1,1,1)")
    if 2 <= start < 8:
        db.execute("CREATE UNIQUE INDEX index_settlement_groups_one_forming ON settlement_groups(state) WHERE state='FORMING'")
    if start >= 3:
        db.execute("UPDATE order_lines SET deliveryWeight='2',deliveryTariff='25',deliveryRate='13.25',deliveryPlanDate='2026-11-11'")
    if start >= 4:
        db.execute('UPDATE orders SET manualDeliveryPriceMinor=0')
    if start >= 5:
        db.execute("UPDATE orders SET orderRate='13.25'")
    if start >= 12:
        migrate(db, 11)
    if start == 12:
        db.execute("UPDATE order_lines SET quantity=NULL,saleUnitPriceMinor=NULL,productUrl='saved-url'")
        db.execute("INSERT INTO order_line_images VALUES('photo','line',0,X'0102')")
    if start >= 13:
        db.execute('ALTER TABLE order_lines ADD COLUMN comment TEXT')
    if start >= 14:
        migrate(db, 13)
    if start >= 15:
        migrate(db, 14)
    if start >= 16:
        migrate(db, 15)
    for version in range(start, CURRENT):
        migrate(db, version)
        compare(db, version + 1)
    # The v8 migration removes the Room-invisible partial index.
    assert not db.execute("SELECT 1 FROM sqlite_master WHERE type='index' AND name='index_settlement_groups_one_forming'").fetchone()
    assert db.execute("SELECT 1 FROM sqlite_master WHERE type='trigger' AND name='settlement_groups_one_forming_insert'").fetchone()
    assert db.execute("SELECT 1 FROM sqlite_master WHERE type='trigger' AND name='settlement_groups_one_forming_update'").fetchone()
    assert db.execute('SELECT receivedPaymentMinor,comment FROM orders').fetchone() == (500000, 'original')
    assert db.execute('SELECT withdrawn,transferred,paid,received FROM orders').fetchone() == (0, 0, 0, 0)
    assert db.execute('SELECT carriedForward FROM orders').fetchone() == (0,)
    assert db.execute('SELECT orderRate FROM orders').fetchone() == (('13.25' if start >= 3 else None),)
    assert db.execute('SELECT manualDeliveryPriceMinor FROM orders').fetchone() == ((0 if start >= 4 else None),)
    assert db.execute("SELECT amount FROM cost_entries WHERE id='legacy-delivery'").fetchone() == ('350',)
    assert db.execute('SELECT count(*) FROM delivery_payments').fetchone() == (0,)
    assert db.execute('SELECT productUrl FROM order_lines WHERE id=\'line\'').fetchone() == (('saved-url' if start == 12 else None),)
    if start == 12:
        assert db.execute('SELECT quantity,saleUnitPriceMinor FROM order_lines').fetchone() == (None, None)
        assert db.execute('SELECT jpeg FROM order_line_images').fetchone() == (bytes([1, 2]),)
    assert db.execute('SELECT comment FROM order_lines').fetchone() == (None,)
    assert db.execute('SELECT receivedQuantity,receiptComplete FROM order_lines').fetchone() == ('0', 0)
    assert db.execute('SELECT count(*) FROM order_problems').fetchone() == (0,)
    db.close()
    print(f'PASS: {start}->{CURRENT}; schemas, amounts, rates, null/zero, legacy costs and empty action marks preserved')

with sqlite3.connect(':memory:') as db:
    create(db, schema(13))
    db.executemany('INSERT INTO settlement_groups VALUES(?,?,?,0,1,1,1,1)', [
        ('shipping', 1, 'IN_DELIVERY'), ('completed', 2, 'COMPLETED'), ('forming', 3, 'FORMING'),
    ])
    db.executemany("""
        INSERT INTO orders(id,number,date,counterparty,groupId,receivedPaymentMinor,comment,
            costsConfirmed,calculationState,createdAt,updatedAt,revision,withdrawn,transferred,received)
        VALUES(?,?,'2026-11-11','Тест',?,0,'',0,'INCOMPLETE',1,1,1,1,1,?)
    """, [('shipping', 1, 'shipping', 0), ('completed', 2, 'completed', 1), ('forming', 3, 'forming', 1)])
    migrate(db, 13)
    assert db.execute('SELECT withdrawn,transferred,paid,received FROM orders ORDER BY number').fetchall() == [
        (1, 1, 0, 0), (1, 1, 1, 1), (1, 1, 0, 1),
    ]
    assert db.execute('SELECT state FROM settlement_groups ORDER BY number').fetchall() == [
        ('AWAITING_PAYMENT',), ('COMPLETED',), ('FORMING',),
    ]
    print('PASS: existing in-progress, completed and forming groups retain their original marks')

with sqlite3.connect(':memory:') as db:
    create(db, schema(6))
    for version in range(6, 14):
        migrate(db, version)
    db.execute("INSERT INTO settlement_groups VALUES('g',1,'IN_DELIVERY',0,1,1,1,1)")
    db.execute("INSERT INTO products VALUES('p','Товар',NULL,NULL,NULL,'[]',1,1,1)")
    db.executemany("""INSERT INTO orders(id,number,date,counterparty,groupId,receivedPaymentMinor,comment,
        costsConfirmed,calculationState,createdAt,updatedAt,revision,withdrawn,transferred,received,paid)
        VALUES(?,?,'2026-11-11','Тест','g',500000,'',0,'INCOMPLETE',1,1,1,1,1,?,1)""",
        [('complete', 1, 1), ('waiting', 2, 0)])
    db.executemany("""INSERT INTO order_lines(id,orderId,productId,productNameSnapshot,quantity,createdAt,updatedAt,revision)
        VALUES(?,?,'p','Товар',?,1,1,1)""", [('a','complete','5.25'),('b','complete',None),('c','waiting','2')])
    db.execute("INSERT INTO order_line_images VALUES('img','a',0,X'0102')")
    migrate(db, 14)
    migrate(db, 15)
    compare(db, 16)
    assert db.execute('SELECT receivedQuantity,receiptComplete FROM order_lines ORDER BY id').fetchall() == [('5.25', 1), (None, 1), ('0', 0)]
    assert db.execute('SELECT receivedPaymentMinor,received,paid FROM orders ORDER BY number').fetchall() == [(500000, 1, 1), (500000, 0, 1)]
    assert db.execute('SELECT jpeg FROM order_line_images').fetchone() == (bytes([1, 2]),)
    print('PASS: v14 receipt migration preserves full, unknown and pending quantities and attachments')

    assert db.execute('SELECT count(*) FROM order_problems').fetchone() == (0,)
    db.execute("INSERT INTO order_problems VALUES('case','complete','Возврат','',2,2,NULL,'',1)")
    assert db.execute("SELECT reason,resolvedAt FROM order_problems WHERE orderId='complete'").fetchone() == ('Возврат',None)
    assert not db.execute('PRAGMA foreign_key_check').fetchall()
    print('PASS: v15->16 problem register is initially empty and linked to the preserved order')
    migrate(db, 16)
    compare(db, CURRENT)
    assert db.execute('SELECT carriedForward FROM orders ORDER BY number').fetchall() == [(0,), (0,)]
    assert db.execute('SELECT receivedQuantity,receiptComplete FROM order_lines ORDER BY id').fetchall() == [('5.25', 1), (None, 1), ('0', 0)]
    assert db.execute("SELECT reason,resolvedAt FROM order_problems WHERE orderId='complete'").fetchone() == ('Возврат', None)
    print('PASS: v16->17 retains receipts and control history with transfer flag initialized to false')
