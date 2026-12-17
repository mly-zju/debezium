/*
 * Copyright Debezium Authors.
 *
 * Licensed under the Apache Software License version 2.0, available at http://www.apache.org/licenses/LICENSE-2.0
 */
package io.debezium.connector.sqlserver;

import static org.assertj.core.api.Assertions.fail;

import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.kafka.connect.data.Field;
import org.apache.kafka.connect.data.Struct;
import org.apache.kafka.connect.source.SourceRecord;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.debezium.config.Configuration;
import io.debezium.connector.sqlserver.SqlServerConnectorConfig.SnapshotMode;
import io.debezium.connector.sqlserver.util.TestHelper;
import io.debezium.data.Envelope;
import io.debezium.doc.FixFor;
import io.debezium.embedded.async.AbstractAsyncEngineConnectorTest;
import io.debezium.util.Testing;

/**
 * Integration tests for a table whose column names differ only by case ({@code Id}/{@code id}, {@code Code}/{@code code},
 * {@code Note}/{@code note}), in a database with a case-sensitive collation. Every event must carry both columns of each
 * pair, each with its own value.
 */
public class SqlServerCaseOnlyColumnNamesIT extends AbstractAsyncEngineConnectorTest {

    private static final String COLLATION = "Latin1_General_CS_AS";
    private static final String TOPIC = "server1.testDB1.dbo.pair";

    private SqlServerConnection connection;
    private SoftAssertions soft;

    @BeforeEach
    void before() throws SQLException, InterruptedException {
        soft = new SoftAssertions();
        TestHelper.createTestDatabase(TestHelper.TEST_DATABASE_1, COLLATION);
        connection = TestHelper.testConnection();
        connection.execute(
                "CREATE TABLE pair (pair_id int PRIMARY KEY, Id int NOT NULL, id int NOT NULL, Code varchar(10) NOT NULL, code varchar(10) NULL, Note varchar(10) NULL)",
                "CREATE TABLE debezium_signal (id varchar(64), type varchar(32), data varchar(2048))");
        TestHelper.enableTableCdc(connection, "pair");
        TestHelper.enableTableCdc(connection, "debezium_signal");
        TestHelper.adjustCdcPollingInterval(connection, 1);

        initializeConnectorTestFramework();
        Testing.Files.delete(TestHelper.SCHEMA_HISTORY_PATH);
        Thread.sleep(Duration.ofSeconds(TestHelper.waitTimeForLsnTimeMapping()).toMillis());
    }

    @AfterEach
    void after() throws SQLException {
        stopConnector();
        if (connection != null) {
            connection.close();
        }
    }

    private Configuration.Builder config(SnapshotMode mode) {
        return TestHelper.defaultConfig()
                .with(SqlServerConnectorConfig.SNAPSHOT_MODE, mode)
                .with(SqlServerConnectorConfig.TABLE_INCLUDE_LIST, "dbo.pair,dbo.debezium_signal")
                .with(SqlServerConnectorConfig.SIGNAL_DATA_COLLECTION, "testDB1.dbo.debezium_signal");
    }

    /** Insert statement for row n; every column of every row carries a distinct value. */
    private static String insert(int n) {
        return String.format("INSERT INTO pair (pair_id, Id, id, Code, code, Note) VALUES (%d, %d, %d, 'UP%d', 'lo%d', 'N%d')",
                n, 100 * n + 1, 100 * n + 2, n, n, n);
    }

    private static String insertWithLowerNote(int n) {
        return String.format("INSERT INTO pair (pair_id, Id, id, Code, code, Note, note) VALUES (%d, %d, %d, 'UP%d', 'lo%d', 'N%d', 'n%d')",
                n, 100 * n + 1, 100 * n + 2, n, n, n, n);
    }

    /** Inserts rows 1..count and waits until the CDC capture job has written the last one to the change table. */
    private void preload(int count) throws SQLException {
        for (int n = 1; n <= count; n++) {
            connection.execute(insert(n));
        }
        final int last = count;
        TestHelper.waitForCdcRecord(connection, "pair", rs -> rs.getInt("pair_id") == last);
    }

    private static Map<String, Object> expected(int n, boolean withLowerNote) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("pair_id", n);
        row.put("Id", 100 * n + 1);
        row.put("id", 100 * n + 2);
        row.put("Code", "UP" + n);
        row.put("code", "lo" + n);
        row.put("Note", "N" + n);
        if (withLowerNote) {
            row.put("note", "n" + n);
        }
        return row;
    }

    private static Map<String, Object> actual(Struct struct) {
        final Map<String, Object> map = new LinkedHashMap<>();
        for (Field field : struct.schema().fields()) {
            map.put(field.name(), struct.get(field));
        }
        return map;
    }

    private static String dump(SourceRecord record) {
        final StringBuilder sb = new StringBuilder();
        sb.append("topic=").append(record.topic());
        sb.append(" key=").append(record.key() instanceof Struct k ? actual(k) : record.key());
        if (record.value() instanceof Struct v) {
            if (v.schema().field(Envelope.FieldName.OPERATION) != null) {
                sb.append(" op=").append(v.get(Envelope.FieldName.OPERATION));
                sb.append(" before=").append(v.getStruct(Envelope.FieldName.BEFORE) == null ? null : actual(v.getStruct(Envelope.FieldName.BEFORE)));
                sb.append(" after=").append(v.getStruct(Envelope.FieldName.AFTER) == null ? null : actual(v.getStruct(Envelope.FieldName.AFTER)));
            }
            else {
                sb.append(" value=").append(actual(v));
            }
        }
        else {
            sb.append(" value=").append(record.value());
        }
        return sb.toString();
    }

    /** Consumes {@code total} records of any topic, and returns those of the pair topic. */
    private List<SourceRecord> consume(int total) throws InterruptedException {
        final List<SourceRecord> result = new ArrayList<>();
        final List<SourceRecord> records = consumeRecordsByTopic(total).recordsForTopic(TOPIC);
        if (records != null) {
            result.addAll(records);
        }
        return result;
    }

    private SourceRecord single(int count, int index) throws InterruptedException {
        final List<SourceRecord> records = consume(count);
        if (records.size() <= index) {
            fail("Expected at least " + (index + 1) + " records for " + TOPIC + " but got " + records.size());
        }
        return records.get(index);
    }

    private void assertKey(SourceRecord record, int n) {
        soft.assertThat(actual((Struct) record.key())).as("key: " + dump(record)).isEqualTo(Map.of("pair_id", n));
    }

    private void assertAfter(SourceRecord record, int n, boolean withLowerNote, String op) {
        final Struct value = (Struct) record.value();
        soft.assertThat(value.get(Envelope.FieldName.OPERATION)).as(dump(record)).isEqualTo(op);
        soft.assertThat(actual(value.getStruct(Envelope.FieldName.AFTER))).as("after: " + dump(record)).isEqualTo(expected(n, withLowerNote));
    }

    @Test
    @FixFor("debezium/dbz#3333")
    void initialSnapshot() throws Exception {
        preload(2);
        start(SqlServerConnector.class, config(SnapshotMode.INITIAL).build());
        assertConnectorIsRunning();

        final List<SourceRecord> records = consume(2);
        soft.assertThat(records).as("snapshot records").hasSize(2);
        for (int i = 0; i < Math.min(2, records.size()); i++) {
            assertKey(records.get(i), i + 1);
            assertAfter(records.get(i), i + 1, false, "r");
        }
        soft.assertAll();
    }

    @Test
    @FixFor("debezium/dbz#3333")
    void streamingInsertUpdateDelete() throws Exception {
        start(SqlServerConnector.class, config(SnapshotMode.NO_DATA).build());
        assertConnectorIsRunning();
        TestHelper.waitForStreamingStarted();

        connection.execute(insert(1));
        SourceRecord insert = single(1, 0);
        assertKey(insert, 1);
        assertAfter(insert, 1, false, "c");

        connection.execute("UPDATE pair SET Id = 901, id = 902, Code = 'UPX', code = 'lox', Note = 'NX' WHERE pair_id = 1");
        final SourceRecord update = single(1, 0);
        assertKey(update, 1);
        final Struct updateValue = (Struct) update.value();
        soft.assertThat(updateValue.get(Envelope.FieldName.OPERATION)).as(dump(update)).isEqualTo("u");
        soft.assertThat(actual(updateValue.getStruct(Envelope.FieldName.BEFORE))).as("update before: " + dump(update)).isEqualTo(expected(1, false));
        final Map<String, Object> updated = new LinkedHashMap<>();
        updated.put("pair_id", 1);
        updated.put("Id", 901);
        updated.put("id", 902);
        updated.put("Code", "UPX");
        updated.put("code", "lox");
        updated.put("Note", "NX");
        soft.assertThat(actual(updateValue.getStruct(Envelope.FieldName.AFTER))).as("update after: " + dump(update)).isEqualTo(updated);

        connection.execute("DELETE FROM pair WHERE pair_id = 1");
        final List<SourceRecord> delete = consume(2);
        soft.assertThat(delete).as("delete + tombstone").hasSize(2);
        if (delete.isEmpty()) {
            soft.assertAll();
            return;
        }
        assertKey(delete.get(0), 1);
        final Struct deleteValue = (Struct) delete.get(0).value();
        soft.assertThat(deleteValue.get(Envelope.FieldName.OPERATION)).as(dump(delete.get(0))).isEqualTo("d");
        soft.assertThat(actual(deleteValue.getStruct(Envelope.FieldName.BEFORE))).as("delete before: " + dump(delete.get(0))).isEqualTo(updated);
        soft.assertAll();
    }

    @Test
    @FixFor("debezium/dbz#3333")
    void schemaChangeWhileStreaming() throws Exception {
        start(SqlServerConnector.class, config(SnapshotMode.NO_DATA).build());
        assertConnectorIsRunning();
        TestHelper.waitForStreamingStarted();

        connection.execute(insert(1));
        final SourceRecord before = single(1, 0);
        assertAfter(before, 1, false, "c");

        // Add a column pairing by case with the existing Note, and create a second capture instance.
        connection.execute("ALTER TABLE pair ADD note varchar(10) NULL");
        TestHelper.enableTableCdc(connection, "pair", "pair_v2");
        TestHelper.waitForMaxLsnPastChangeTablesStartLsn(connection);

        connection.execute(insertWithLowerNote(2));
        connection.execute(insertWithLowerNote(3));
        final List<SourceRecord> after = consume(2);
        soft.assertThat(after).as("records after schema change").hasSize(2);
        for (int i = 0; i < Math.min(2, after.size()); i++) {
            assertKey(after.get(i), i + 2);
            assertAfter(after.get(i), i + 2, true, "c");
        }
        soft.assertAll();
    }

    @Test
    @FixFor("debezium/dbz#3333")
    void restartRecoversSchemaHistory() throws Exception {
        preload(1);
        final Configuration config = config(SnapshotMode.INITIAL).build();
        start(SqlServerConnector.class, config);
        assertConnectorIsRunning();
        final SourceRecord snapshot = single(1, 0);
        assertAfter(snapshot, 1, false, "r");
        TestHelper.waitForStreamingStarted();

        stopConnector();
        connection.execute(insert(2));

        start(SqlServerConnector.class, config);
        assertConnectorIsRunning();
        final SourceRecord restarted = single(1, 0);
        assertKey(restarted, 2);
        assertAfter(restarted, 2, false, "c");
        soft.assertAll();
    }

    @Test
    @FixFor("debezium/dbz#3333")
    void incrementalSnapshot() throws Exception {
        preload(3);
        start(SqlServerConnector.class, config(SnapshotMode.INITIAL).build());
        assertConnectorIsRunning();
        TestHelper.waitForStreamingStarted();

        // Drain the initial snapshot (op=r), so that only incremental snapshot reads remain afterwards.
        final List<SourceRecord> initial = consume(3);
        soft.assertThat(initial).as("initial snapshot records (drained)").hasSize(3);

        connection.execute("INSERT INTO debezium_signal VALUES ('signal-1', 'execute-snapshot', "
                + "'{\"data-collections\": [\"testDB1.dbo.pair\"]}')");

        // The signal table emits the signal row and the two window watermarks (3 records) next to the 3 snapshot reads.
        final List<SourceRecord> records = consume(6);
        soft.assertThat(records).as("incremental snapshot records").hasSize(3);
        for (int i = 0; i < Math.min(3, records.size()); i++) {
            assertKey(records.get(i), i + 1);
            assertAfter(records.get(i), i + 1, false, "r");
        }
        soft.assertAll();
    }
}
