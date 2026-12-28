package com.dndprep.shared.jooq;

import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Types;
import java.util.Objects;
import org.jooq.Binding;
import org.jooq.BindingGetResultSetContext;
import org.jooq.BindingGetSQLInputContext;
import org.jooq.BindingGetStatementContext;
import org.jooq.BindingRegisterContext;
import org.jooq.BindingSQLContext;
import org.jooq.BindingSetSQLOutputContext;
import org.jooq.BindingSetStatementContext;
import org.jooq.Converter;
import org.jooq.impl.DSL;
import org.jspecify.annotations.Nullable;

/**
 * jOOQ binding for pgvector's {@code vector} column type mapped to {@code float[]}.
 */
public final class PgVectorBinding implements Binding<Object, float[]> {

    private static final Converter<Object, float[]> CONVERTER = new PgVectorConverter();

    @Override
    public Converter<Object, float[]> converter() {
        return CONVERTER;
    }

    @Override
    public void sql(BindingSQLContext<float[]> ctx) throws SQLException {
        ctx.render().visit(DSL.val(CONVERTER.to(ctx.value()))).sql("::public.vector");
    }

    @Override
    public void register(BindingRegisterContext<float[]> ctx) throws SQLException {
        ctx.statement().registerOutParameter(ctx.index(), Types.OTHER);
    }

    @Override
    public void set(BindingSetStatementContext<float[]> ctx) throws SQLException {
        Object encoded = CONVERTER.to(ctx.value());
        if (encoded == null) {
            ctx.statement().setNull(ctx.index(), Types.OTHER);
        } else {
            ctx.statement().setString(ctx.index(), encoded.toString());
        }
    }

    @Override
    public void set(BindingSetSQLOutputContext<float[]> ctx) throws SQLException {
        throw new SQLFeatureNotSupportedException("SQLOutput is not supported for PgVectorBinding");
    }

    @Override
    public void get(BindingGetResultSetContext<float[]> ctx) throws SQLException {
        ctx.convert(CONVERTER).value(ctx.resultSet().getString(ctx.index()));
    }

    @Override
    public void get(BindingGetStatementContext<float[]> ctx) throws SQLException {
        ctx.convert(CONVERTER).value(ctx.statement().getString(ctx.index()));
    }

    @Override
    public void get(BindingGetSQLInputContext<float[]> ctx) throws SQLException {
        throw new SQLFeatureNotSupportedException("SQLInput is not supported for PgVectorBinding");
    }

    private static final class PgVectorConverter implements Converter<Object, float[]> {

        @Override
        public float @Nullable [] from(@Nullable Object databaseObject) {
            if (databaseObject == null) {
                return null;
            }
            String text = Objects.toString(databaseObject).trim();
            if (text.length() < 2 || text.charAt(0) != '[' || text.charAt(text.length() - 1) != ']') {
                throw new IllegalArgumentException("Invalid pgvector representation: " + text);
            }
            String body = text.substring(1, text.length() - 1).trim();
            if (body.isEmpty()) {
                return new float[0];
            }
            String[] parts = body.split(",");
            float[] vector = new float[parts.length];
            for (int i = 0; i < parts.length; i++) {
                vector[i] = Float.parseFloat(parts[i].trim());
            }
            return vector;
        }

        @Override
        public @Nullable Object to(float @Nullable [] userObject) {
            if (userObject == null) {
                return null;
            }
            StringBuilder sb = new StringBuilder(userObject.length * 8 + 2);
            sb.append('[');
            for (int i = 0; i < userObject.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(userObject[i]);
            }
            sb.append(']');
            return sb.toString();
        }

        @Override
        public Class<Object> fromType() {
            return Object.class;
        }

        @Override
        public Class<float[]> toType() {
            return float[].class;
        }
    }
}
