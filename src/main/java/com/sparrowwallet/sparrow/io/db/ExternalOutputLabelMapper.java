package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;

public class ExternalOutputLabelMapper implements RowMapper<Map.Entry<HashIndex, String>> {
    @Override
    public Map.Entry<HashIndex, String> map(ResultSet rs, StatementContext ctx) throws SQLException {
        HashIndex output = new HashIndex(Sha256Hash.wrap(rs.getBytes("txid")), rs.getLong("index"));
        String label = rs.getString("label");

        return new Map.Entry<>() {
            @Override
            public HashIndex getKey() {
                return output;
            }

            @Override
            public String getValue() {
                return label;
            }

            @Override
            public String setValue(String value) {
                return null;
            }
        };
    }
}
