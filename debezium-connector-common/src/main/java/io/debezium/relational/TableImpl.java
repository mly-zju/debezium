/*
 * Copyright Debezium Authors.
 *
 * Licensed under the Apache Software License version 2.0, available at http://www.apache.org/licenses/LICENSE-2.0
 */
package io.debezium.relational;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.debezium.annotation.PackagePrivate;
import io.debezium.util.Interner;
import io.debezium.util.Strings;

/**
 * The default {@link Table} implementation.
 * <p>
 * A connector that needs to carry additional table metadata subclasses this class, adds its own fields,
 * and creates instances from its own {@link TableEditorImpl} subclass. Equality requires the same class, so
 * a TableImpl and a subclass instance are never equal in either direction, because {@link Tables} and
 * {@link Interner} rely on equality to detect a changed table and one must never stand in for the other.
 * A subclass that adds fields must override {@link #equals(Object)} to compare them after the base fields and
 * {@link #hashCode()} to combine the base hash code with the same fields. It should also override
 * {@link #edit()} and {@link #appendExtensions(StringBuilder, String)}.
 * The extra fields add metadata and never change identity, which stays with the table identifier.
 */
public class TableImpl implements Table {

    private static final Logger LOGGER = LoggerFactory.getLogger(TableImpl.class);

    private final TableId id;
    private final List<Column> columnDefs;
    private final List<String> pkColumnNames;
    private final Map<String, Column> columnsByName;
    private final Map<String, Column> columnsByNameIgnoringCase;
    private final boolean exactColumnNames;
    private final String defaultCharsetName;
    private final String comment;
    private final List<Attribute> attributes;

    @PackagePrivate
    TableImpl(Table table) {
        this(table.id(), table.columns(), table.primaryKeyColumnNames(), table.defaultCharsetName(), table.comment(), table.attributes(),
                table instanceof TableImpl && ((TableImpl) table).exactColumnNames);
    }

    /**
     * Creates a table from the current state of the given editor, applying the editor's default character set
     * to every column. Subclasses call this constructor and then copy their own fields from their own editor type.
     *
     * @param editor the editor whose state is copied; may not be null
     */
    protected TableImpl(TableEditor editor) {
        this(editor.tableId(), columnsWithTableCharset(editor), editor.primaryKeyColumnNames(), editor.defaultCharsetName(),
                editor.comment(), editor.attributes(), editor instanceof TableEditorImpl && ((TableEditorImpl) editor).hasExactColumnNames());
    }

    protected TableImpl(TableId id, List<Column> sortedColumns, List<String> pkColumnNames, String defaultCharsetName, String comment,
                        List<Attribute> attributes) {
        this(id, sortedColumns, pkColumnNames, defaultCharsetName, comment, attributes, false);
    }

    /**
     * @param exactColumnNames {@code true} if columns whose names differ only by case are distinct columns, and
     *            {@link #edit()} must return an editor with the same behavior
     */
    protected TableImpl(TableId id, List<Column> sortedColumns, List<String> pkColumnNames, String defaultCharsetName, String comment,
                        List<Attribute> attributes, boolean exactColumnNames) {
        this.exactColumnNames = exactColumnNames;
        this.id = Interner.intern(id);
        this.columnDefs = internKeepingNames(Collections.unmodifiableList(sortedColumns));
        this.pkColumnNames = pkColumnNames == null ? Collections.emptyList() : Interner.intern(Collections.unmodifiableList(pkColumnNames));
        Map<String, Column> defsByName = new HashMap<>();
        // folded name -> column; a null value marks several columns whose names differ only by case
        Map<String, Column> defsByNameIgnoringCase = new HashMap<>();
        for (Column def : this.columnDefs) {
            defsByName.put(Interner.intern(def.name()), def);
            final String folded = foldCase(def.name());
            final boolean ambiguous = defsByNameIgnoringCase.containsKey(folded);
            defsByNameIgnoringCase.put(folded, ambiguous ? null : def);
            if (ambiguous && !exactColumnNames) {
                LOGGER.warn("Table '{}' has columns whose names differ only by case ('{}'); a lookup by a name that matches none of them exactly finds no column",
                        this.id, def.name());
            }
        }
        this.columnsByName = internKeepingNames(Collections.unmodifiableMap(defsByName));
        this.columnsByNameIgnoringCase = internKeepingNames(Collections.unmodifiableMap(defsByNameIgnoringCase));
        this.defaultCharsetName = Interner.intern(defaultCharsetName);
        this.comment = Interner.intern(comment);
        this.attributes = attributes == null ? null : Interner.intern(Collections.unmodifiableList(attributes));
    }

    /**
     * Interns the column list, but never returns a pooled list whose column names differ in case from the given one.
     * Column equality ignores the case of the name, so without this check a list holding {@code id} could be
     * replaced by a pooled list holding {@code Id}.
     */
    private static List<Column> internKeepingNames(List<Column> columns) {
        final List<Column> interned = Interner.intern(columns);
        return interned == columns || sameColumnNames(interned, columns) ? interned : columns;
    }

    /**
     * Folds the case of a name the way {@link String#CASE_INSENSITIVE_ORDER} compares it, character by character, so
     * that two names fold to the same string exactly when that comparator finds them equal.
     */
    private static String foldCase(String name) {
        final char[] chars = name.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            chars[i] = Character.toLowerCase(Character.toUpperCase(chars[i]));
        }
        return new String(chars);
    }

    /**
     * Interns a name-to-column map, but never returns a pooled map whose columns are named differently from the given
     * one. Column equality ignores the case of the name, so without this check the case-insensitive lookup map of a table
     * holding {@code id} could be replaced by the map of another table holding {@code Id}. A {@code null} value marks
     * an ambiguous name and must stay {@code null}.
     */
    private static Map<String, Column> internKeepingNames(Map<String, Column> columnsByName) {
        final Map<String, Column> interned = Interner.intern(columnsByName);
        if (interned == columnsByName) {
            return interned;
        }
        for (Map.Entry<String, Column> entry : columnsByName.entrySet()) {
            final Column pooled = interned.get(entry.getKey());
            final Column own = entry.getValue();
            if (own == null ? pooled != null : pooled == null || !pooled.name().equals(own.name())) {
                return columnsByName;
            }
        }
        return interned;
    }

    /**
     * Interns the table, but never returns a pooled table whose column names differ in case from the given one.
     *
     * @param table the table to intern; may not be null
     * @return the pooled table, or the given table when the pooled one names its columns differently
     * @param <T> the table type
     */
    static <T extends Table> T internKeepingNames(T table) {
        final T interned = Interner.intern(table);
        return interned == table || sameColumnNames(interned.columns(), table.columns()) ? interned : table;
    }

    /**
     * Interns the column, but never returns a pooled column whose name differs in case from the given one.
     *
     * @param column the column to intern; may not be null
     * @return the pooled column, or the given column when the pooled one has a differently cased name
     * @param <T> the column type
     */
    static <T extends Column> T internKeepingName(T column) {
        final T interned = Interner.intern(column);
        return interned == column || interned.name().equals(column.name()) ? interned : column;
    }

    private static boolean sameColumnNames(List<Column> a, List<Column> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).name().equals(b.get(i).name())) {
                return false;
            }
        }
        return true;
    }

    private static List<Column> columnsWithTableCharset(TableEditor editor) {
        final String defaultCharsetName = editor.defaultCharsetName();
        final List<Column> columns = new ArrayList<>();
        for (Column column : editor.columns()) {
            columns.add(column.edit().charsetNameOfTable(defaultCharsetName).create());
        }
        return columns;
    }

    @Override
    public TableId id() {
        return id;
    }

    @Override
    public List<String> primaryKeyColumnNames() {
        return pkColumnNames;
    }

    @Override
    public List<Column> columns() {
        return columnDefs;
    }

    @Override
    public List<String> retrieveColumnNames() {
        return columnDefs.stream()
                .map(Column::name)
                .collect(Collectors.toList());
    }

    @Override
    public Column columnWithName(String name) {
        final Column exact = columnsByName.get(name);
        if (exact != null) {
            return exact;
        }
        // case-insensitive fallback, only when it is unambiguous
        return columnsByNameIgnoringCase.get(foldCase(name));
    }

    @Override
    public String defaultCharsetName() {
        return defaultCharsetName;
    }

    @Override
    public String comment() {
        return comment;
    }

    @Override
    public List<Attribute> attributes() {
        return attributes;
    }

    @Override
    public Attribute attributeWithName(String name) {
        if (attributes == null) {
            return null;
        }
        return attributes.stream().filter(a -> name.equalsIgnoreCase(a.name())).findFirst().orElse(null);
    }

    /**
     * @return {@code true} if this table keeps columns whose names differ only by case as distinct columns
     */
    public boolean hasExactColumnNames() {
        return exactColumnNames;
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public boolean equals(Object obj) {
        if (obj == this) {
            return true;
        }
        // Only the same class is equal, so equality stays symmetric with subclasses and a TableImpl
        // and a subclass instance never stand in for each other
        if (obj != null && obj.getClass() == getClass()) {
            final Table that = (Table) obj;
            final boolean exact = this.exactColumnNames;
            return this.id().equals(that.id())
                    && this.columns().equals(that.columns())
                    && exact == ((TableImpl) that).exactColumnNames
                    // column equality ignores the case of the name, so in exact mode a table whose columns differ
                    // only in case (for example Val and val swapped) must not stand in for this one
                    && (!exact || sameColumnNames(this.columns(), that.columns()))
                    && this.primaryKeyColumnNames().equals(that.primaryKeyColumnNames())
                    && Strings.equalsIgnoreCase(this.defaultCharsetName(), that.defaultCharsetName());
        }
        return false;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        toString(sb, "");
        return sb.toString();
    }

    public void toString(StringBuilder sb, String prefix) {
        if (prefix == null) {
            prefix = "";
        }
        sb.append(prefix).append("columns: {").append(System.lineSeparator());
        for (Column defn : columnDefs) {
            sb.append(prefix).append("  ").append(defn).append(System.lineSeparator());
        }
        sb.append(prefix).append("}").append(System.lineSeparator());
        sb.append(prefix).append("primary key: ").append(primaryKeyColumnNames()).append(System.lineSeparator());
        sb.append(prefix).append("default charset: ").append(defaultCharsetName()).append(System.lineSeparator());
        sb.append(prefix).append("comment: ").append(comment()).append(System.lineSeparator());
        sb.append(prefix).append("attributes: {").append(System.lineSeparator());
        if (attributes != null) {
            for (Attribute attribute : attributes) {
                sb.append(prefix).append("  ").append(attribute).append(System.lineSeparator());
            }
        }
        sb.append(prefix).append("}").append(System.lineSeparator());
        appendExtensions(sb, prefix);
    }

    /**
     * Appends any subclass-specific state to the {@link #toString()} output. The default appends nothing.
     *
     * @param sb the builder holding the base table rendering; never null
     * @param prefix the line prefix in use; never null
     */
    protected void appendExtensions(StringBuilder sb, String prefix) {
    }

    @Override
    public TableEditor edit() {
        return copyTo(new TableEditorImpl(exactColumnNames));
    }

    /**
     * Copies the state of this table into the given editor and returns that editor. Subclasses call this
     * from their own {@link #edit()} with their own editor type and then set their additional fields.
     *
     * @param editor the editor to populate; may not be null
     * @return the given editor
     * @param <E> the editor type
     */
    protected <E extends TableEditor> E copyTo(E editor) {
        editor.tableId(id)
                .setColumns(columnDefs)
                .setPrimaryKeyNames(pkColumnNames)
                .setDefaultCharsetName(defaultCharsetName)
                .setComment(comment);
        if (attributes != null) {
            editor.addAttributes(attributes);
        }
        return editor;
    }
}
