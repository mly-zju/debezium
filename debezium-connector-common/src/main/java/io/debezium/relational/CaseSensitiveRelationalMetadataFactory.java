/*
 * Copyright Debezium Authors.
 *
 * Licensed under the Apache Software License version 2.0, available at http://www.apache.org/licenses/LICENSE-2.0
 */
package io.debezium.relational;

import io.debezium.common.annotation.Incubating;

/**
 * A {@link RelationalMetadataFactory} for databases that allow columns whose names differ only by case, such as
 * {@code Id} and {@code id} on a case-sensitive SQL Server database. Its table editors key columns by their exact
 * name, and tables built from them keep that behavior through {@link Table#edit()}.
 */
@Incubating
public final class CaseSensitiveRelationalMetadataFactory implements RelationalMetadataFactory {

    public static final CaseSensitiveRelationalMetadataFactory INSTANCE = new CaseSensitiveRelationalMetadataFactory();

    private CaseSensitiveRelationalMetadataFactory() {
    }

    @Override
    public ColumnEditorImpl columnEditor() {
        return new ColumnEditorImpl();
    }

    @Override
    public TableEditorImpl tableEditor() {
        return new TableEditorImpl(true);
    }

    @Override
    public boolean exactColumnNames() {
        return true;
    }
}
