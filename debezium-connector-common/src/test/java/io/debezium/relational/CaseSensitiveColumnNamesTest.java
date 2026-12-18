/*
 * Copyright Debezium Authors.
 *
 * Licensed under the Apache Software License version 2.0, available at http://www.apache.org/licenses/LICENSE-2.0
 */
package io.debezium.relational;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Types;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.debezium.doc.FixFor;
import io.debezium.document.Document;
import io.debezium.relational.history.JsonTableChangeSerializer;

/**
 * Tests the exact-name column mode that lets a table hold columns whose names differ only by case, and that the
 * default mode is unchanged.
 */
public class CaseSensitiveColumnNamesTest {

    private static final TableId ID = new TableId("catalog", "schema", "pair");

    private static Column column(String name, int position) {
        return Column.editor().name(name).type("INT").jdbcType(Types.INTEGER).position(position).create();
    }

    private static TableEditor exactEditor() {
        return CaseSensitiveRelationalMetadataFactory.INSTANCE.tableEditor().tableId(ID);
    }

    private static TableEditor defaultEditor() {
        return DefaultRelationalMetadataFactory.INSTANCE.tableEditor().tableId(ID);
    }

    private static List<String> names(TableEditor editor) {
        return editor.columns().stream().map(Column::name).collect(Collectors.toList());
    }

    private static List<String> names(Table table) {
        return table.columns().stream().map(Column::name).collect(Collectors.toList());
    }

    private static List<Integer> positions(Table table) {
        return table.columns().stream().map(Column::position).collect(Collectors.toList());
    }

    private static TableEditor pairEditor() {
        final TableEditor editor = exactEditor();
        editor.addColumns(column("pair_id", 1), column("Id", 2), column("id", 3), column("Code", 4), column("code", 5));
        editor.setPrimaryKeyNames("pair_id");
        return editor;
    }

    // ---- exact mode ----

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldKeepBothColumnsOfAPairInOrderInExactMode() {
        final Table table = pairEditor().create();
        assertThat(names(table)).containsExactly("pair_id", "Id", "id", "Code", "code");
        assertThat(positions(table)).containsExactly(1, 2, 3, 4, 5);
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldLookUpExactNameFirstInExactMode() {
        final TableEditor editor = pairEditor();
        assertThat(editor.columnWithName("Id").name()).isEqualTo("Id");
        assertThat(editor.columnWithName("id").name()).isEqualTo("id");
        final Table table = editor.create();
        assertThat(table.columnWithName("Id").name()).isEqualTo("Id");
        assertThat(table.columnWithName("id").name()).isEqualTo("id");
        assertThat(table.columnWithName("Code").position()).isEqualTo(4);
        assertThat(table.columnWithName("code").position()).isEqualTo(5);
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldFallBackToUniqueCaseInsensitiveMatchInExactMode() {
        final TableEditor editor = pairEditor();
        assertThat(editor.columnWithName("PAIR_ID").name()).isEqualTo("pair_id");
        assertThat(editor.create().columnWithName("PAIR_ID").name()).isEqualTo("pair_id");
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldReturnNullForAmbiguousNameInExactMode() {
        final TableEditor editor = pairEditor();
        assertThat(editor.columnWithName("ID")).isNull();
        assertThat(editor.columnWithName("CODE")).isNull();
        final Table table = editor.create();
        assertThat(table.columnWithName("ID")).isNull();
        assertThat(table.columnWithName("CODE")).isNull();
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldReplaceOnlyOnExactNameWhenAddingInExactMode() {
        final TableEditor editor = pairEditor();
        editor.addColumn(Column.editor().name("Id").type("BIGINT").jdbcType(Types.BIGINT).position(99).create());
        assertThat(names(editor)).containsExactly("pair_id", "Id", "id", "Code", "code");
        assertThat(editor.columnWithName("Id").typeName()).isEqualTo("BIGINT");
        assertThat(editor.columnWithName("Id").position()).isEqualTo(2);
        assertThat(editor.columnWithName("id").typeName()).isEqualTo("INT");

        // a name that matches case-insensitively but not exactly is a new column, never a replacement
        editor.addColumn(column("ID", 0));
        assertThat(names(editor)).containsExactly("pair_id", "Id", "id", "Code", "code", "ID");
        assertThat(positions(editor.create())).containsExactly(1, 2, 3, 4, 5, 6);
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldRemoveOnlyTheNamedColumnInExactMode() {
        final TableEditor editor = pairEditor();
        editor.removeColumn("id");
        assertThat(names(editor)).containsExactly("pair_id", "Id", "Code", "code");
        assertThat(positions(editor.create())).containsExactly(1, 2, 3, 4);
        // "ID" is now an unambiguous fallback for "Id"
        editor.removeColumn("ID");
        assertThat(names(editor)).containsExactly("pair_id", "Code", "code");
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldNotRemoveAnythingForAmbiguousNameInExactMode() {
        final TableEditor editor = pairEditor();
        editor.removeColumn("ID");
        assertThat(names(editor)).containsExactly("pair_id", "Id", "id", "Code", "code");
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldKeepPrimaryKeyOfOtherPairMemberOnRemoveInExactMode() {
        final TableEditor editor = exactEditor();
        editor.addColumns(column("Id", 1), column("id", 2));
        editor.setPrimaryKeyNames("Id");
        editor.removeColumn("id");
        assertThat(editor.primaryKeyColumnNames()).containsExactly("Id");
        assertThat(editor.create().primaryKeyColumnNames()).containsExactly("Id");
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldReorderByNameInDifferentCaseInExactMode() {
        final TableEditor editor = pairEditor();
        // "PAIR_ID" is the unique fallback of the stored "pair_id"; move it after the last column (append path)
        editor.reorderColumn("PAIR_ID", "code");
        assertThat(names(editor)).containsExactly("Id", "id", "Code", "code", "pair_id");
        assertThat(positions(editor.create())).containsExactly(1, 2, 3, 4, 5);

        // move one half of the pair to the front, and the other after the first column
        editor.reorderColumn("id", null);
        assertThat(names(editor)).containsExactly("id", "Id", "Code", "code", "pair_id");
        editor.reorderColumn("code", "id");
        assertThat(names(editor)).containsExactly("id", "code", "Id", "Code", "pair_id");
        assertThat(positions(editor.create())).containsExactly(1, 2, 3, 4, 5);
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldRenameOnlyTheNamedColumnInExactMode() {
        final TableEditor editor = pairEditor();
        editor.renameColumn("id", "other");
        assertThat(names(editor)).containsExactly("pair_id", "Id", "other", "Code", "code");
        assertThat(positions(editor.create())).containsExactly(1, 2, 3, 4, 5);

        // a case-only rename changes the stored name, and keeps the position and the sibling
        editor.renameColumn("code", "CODE");
        assertThat(names(editor)).containsExactly("pair_id", "Id", "other", "Code", "CODE");
        assertThat(positions(editor.create())).containsExactly(1, 2, 3, 4, 5);
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldCarryPrimaryKeyOnRenameInExactMode() {
        final TableEditor editor = exactEditor();
        editor.addColumns(column("Id", 1), column("id", 2));
        editor.setPrimaryKeyNames("id");
        editor.renameColumn("id", "ID");
        assertThat(names(editor)).containsExactly("Id", "ID");
        assertThat(editor.primaryKeyColumnNames()).containsExactly("ID");
        assertThat(editor.create().primaryKeyColumnNames()).containsExactly("ID");
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldRenameInPlaceToSameNameInExactMode() {
        final TableEditor editor = pairEditor();
        editor.renameColumn("Id", "Id");
        assertThat(names(editor)).containsExactly("pair_id", "Id", "id", "Code", "code");
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldFailRenameForAmbiguousNameInExactMode() {
        final TableEditor editor = pairEditor();
        assertThatThrownBy(() -> editor.renameColumn("ID", "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> editor.reorderColumn("CODE", null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldKeepExactModeThroughEdit() {
        final Table table = pairEditor().create();
        assertThat(((TableImpl) table).hasExactColumnNames()).isTrue();
        final TableEditor edited = table.edit();
        assertThat(names(edited)).containsExactly("pair_id", "Id", "id", "Code", "code");
        edited.addColumn(column("ID", 0));
        edited.removeColumn("code");
        final Table second = edited.create();
        assertThat(names(second)).containsExactly("pair_id", "Id", "id", "Code", "ID");
        assertThat(((TableImpl) second).hasExactColumnNames()).isTrue();
        assertThat(positions(second)).containsExactly(1, 2, 3, 4, 5);
        assertThat(second.edit().columnWithName("id").name()).isEqualTo("id");
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldKeepPairThroughJsonSerializerWithExactFactory() {
        final CaseSensitiveRelationalMetadataFactory factory = CaseSensitiveRelationalMetadataFactory.INSTANCE;
        final JsonTableChangeSerializer serializer = new JsonTableChangeSerializer(factory);
        final Table table = pairEditor().create();

        final Document document = serializer.toDocument(table);
        final Table restored = serializer.fromDocument(ID, document);

        assertThat(names(restored)).containsExactly("pair_id", "Id", "id", "Code", "code");
        assertThat(positions(restored)).containsExactly(1, 2, 3, 4, 5);
        assertThat(restored.primaryKeyColumnNames()).containsExactly("pair_id");
        assertThat(((TableImpl) restored).hasExactColumnNames()).isTrue();
        assertThat(restored).isEqualTo(table);
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldMergePairThroughJsonSerializerWithDefaultFactory() {
        // documents the contrast: only the exact-name factory keeps the pair on recovery
        final JsonTableChangeSerializer serializer = new JsonTableChangeSerializer(DefaultRelationalMetadataFactory.INSTANCE);
        final Document document = serializer.toDocument(pairEditor().create());
        final Table restored = serializer.fromDocument(ID, document);
        assertThat(restored.columns()).hasSize(3);
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldReportExactColumnNamesOnlyForCaseSensitiveFactory() {
        assertThat(CaseSensitiveRelationalMetadataFactory.INSTANCE.exactColumnNames()).isTrue();
        assertThat(DefaultRelationalMetadataFactory.INSTANCE.exactColumnNames()).isFalse();
    }

    // ---- default mode, unchanged ----

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldMergeColumnsDifferingOnlyByCaseInDefaultMode() {
        final TableEditor editor = defaultEditor();
        editor.addColumns(column("Id", 1), column("id", 2));
        assertThat(names(editor)).containsExactly("id");
        assertThat(editor.columnWithName("ID").name()).isEqualTo("id");
        assertThat(editor.columnWithName("Id").name()).isEqualTo("id");
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldLookUpCaseInsensitivelyInDefaultMode() {
        final TableEditor editor = defaultEditor();
        editor.addColumns(column("Alpha", 1), column("beta", 2));
        assertThat(editor.columnWithName("ALPHA").name()).isEqualTo("Alpha");
        final Table table = editor.create();
        assertThat(table.columnWithName("ALPHA").name()).isEqualTo("Alpha");
        assertThat(table.columnWithName("BETA").name()).isEqualTo("beta");
        assertThat(table.columnWithName("gamma")).isNull();
        assertThat(((TableImpl) table).hasExactColumnNames()).isFalse();
        assertThat(((TableImpl) table.edit().create()).hasExactColumnNames()).isFalse();
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldRenameAndReorderAsBeforeInDefaultMode() {
        final TableEditor editor = defaultEditor();
        editor.addColumns(column("A", 1), column("B", 2), column("C", 3));
        editor.renameColumn("b", "B2");
        assertThat(names(editor)).containsExactly("A", "B2", "C");
        editor.renameColumn("a", "A");
        assertThat(names(editor)).containsExactly("A", "B2", "C");
        editor.reorderColumn("A", "C");
        assertThat(names(editor)).containsExactly("B2", "C", "A");
        assertThat(positions(editor.create())).containsExactly(1, 2, 3);
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldResolveExactNameThenUniqueMatchOnTableBuiltDirectly() {
        // a table built without an exact-mode editor but holding a pair (for example by a custom subclass or
        // serializer) must still resolve exact names exactly
        final Table table = new TableImpl(ID, List.of(column("Id", 1), column("id", 2), column("Other", 3)), List.of(), null, null, List.of());
        assertThat(table.columnWithName("Id").position()).isEqualTo(1);
        assertThat(table.columnWithName("id").position()).isEqualTo(2);
        assertThat(table.columnWithName("ID")).isNull();
        assertThat(table.columnWithName("OTHER").name()).isEqualTo("Other");
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldNotInternColumnAsOneWithDifferentlyCasedName() {
        io.debezium.util.Interner.activate(io.debezium.util.Interner.Mode.SHARED);
        try {
            final Column first = Column.editor().name("Id").type("INT").jdbcType(Types.INTEGER).position(2).create();
            final Column second = Column.editor().name("id").type("INT").jdbcType(Types.INTEGER).position(2).create();
            assertThat(second.name()).isEqualTo("id");
            assertThat(first.name()).isEqualTo("Id");
        }
        finally {
            io.debezium.util.Interner.clear();
            io.debezium.util.Interner.activate(io.debezium.util.Interner.Mode.OFF);
        }
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldNotInternTableAsOneWithDifferentlyCasedColumnNames() {
        io.debezium.util.Interner.activate(io.debezium.util.Interner.Mode.SHARED);
        try {
            final Tables tables = new Tables();
            final TableEditor first = exactEditor().addColumns(column("Id", 1), column("id", 2));
            final TableEditor second = exactEditor().addColumns(column("ID", 1), column("ID2", 2));
            final TableEditor third = exactEditor().addColumns(column("id", 1), column("Id", 2));
            tables.overwriteTable(first.create());
            tables.overwriteTable(second.create());
            assertThat(names(tables.forTable(ID))).containsExactly("ID", "ID2");
            tables.overwriteTable(third.create());
            assertThat(names(tables.forTable(ID))).containsExactly("id", "Id");
            tables.updateTable(ID, t -> t.edit().renameColumn("id", "ID").create());
            assertThat(names(tables.forTable(ID))).containsExactly("ID", "Id");
        }
        finally {
            io.debezium.util.Interner.clear();
            io.debezium.util.Interner.activate(io.debezium.util.Interner.Mode.OFF);
        }
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldNotShareCaseInsensitiveLookupBetweenTablesWhenInterning() {
        io.debezium.util.Interner.activate(io.debezium.util.Interner.Mode.SHARED);
        try {
            // two different tables whose only difference is the case of a column name
            final Table first = Table.editor().tableId(new TableId("catalog", "schema", "first")).addColumns(column("Id", 1)).create();
            final Table second = Table.editor().tableId(new TableId("catalog", "schema", "second")).addColumns(column("id", 1)).create();
            assertThat(first.columnWithName("ID").name()).isEqualTo("Id");
            assertThat(second.columnWithName("ID").name()).isEqualTo("id");
        }
        finally {
            io.debezium.util.Interner.clear();
            io.debezium.util.Interner.activate(io.debezium.util.Interner.Mode.OFF);
        }
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldNotTreatTablesWithSwappedPairAsEqualInExactMode() {
        // Val and val swap places, for example after the first is dropped and added again; the columns have the same
        // type and positions, and column equality ignores the case of the name
        final Table before = exactEditor().addColumns(column("pk", 1), column("Val", 2), column("val", 3)).create();
        final Table after = exactEditor().addColumns(column("pk", 1), column("val", 2), column("Val", 3)).create();
        assertThat(after).isNotEqualTo(before);

        final Tables tables = new Tables(false, CaseSensitiveRelationalMetadataFactory.INSTANCE);
        tables.overwriteTable(ID, before.columns(), List.of("pk"), null, List.of());
        tables.drainChanges();
        tables.overwriteTable(ID, after.columns(), List.of("pk"), null, List.of());
        assertThat(tables.drainChanges()).containsExactly(ID);
        assertThat(names(tables.forTable(ID))).containsExactly("pk", "val", "Val");
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldTreatCaseOnlyRenameAsChangeInExactMode() {
        final Table before = exactEditor().addColumns(column("pk", 1), column("Note", 2)).create();
        final Table after = before.edit().renameColumn("Note", "note").create();
        assertThat(names(after)).containsExactly("pk", "note");
        assertThat(after).isNotEqualTo(before);
    }

    @Test
    @FixFor("debezium/dbz#3333")
    public void shouldLookUpNonAsciiNamesIgnoringCaseAsBefore() {
        // the case-insensitive fallback folds names as String.CASE_INSENSITIVE_ORDER does, like the lookup it replaces
        final Table table = Table.editor().tableId(ID).addColumns(column("\u039F\u0394\u039F\u03A3", 1), column("\u0130D", 2)).create();
        assertThat(table.columnWithName("\u03BF\u03B4\u03BF\u03C3").name()).isEqualTo("\u039F\u0394\u039F\u03A3");
        assertThat(table.columnWithName("id").name()).isEqualTo("\u0130D");
    }
}
