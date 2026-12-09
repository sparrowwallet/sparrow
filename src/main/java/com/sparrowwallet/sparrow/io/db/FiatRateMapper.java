package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.FiatRate;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Currency;
import java.util.Map;
import java.util.regex.Pattern;

public class FiatRateMapper implements RowMapper<Map.Entry<FiatRate.Key, FiatRate>> {
    private static final Logger log = LoggerFactory.getLogger(FiatRateMapper.class);

    //The plain text of a rate as it is written, which has no sign or exponent. Checked before the text is parsed, as a number with a large exponent can take unbounded time and memory to use
    private static final Pattern RATE_PATTERN = Pattern.compile("[0-9]{1," + FiatRate.MAX_INTEGER_DIGITS + "}(\\.[0-9]{1," + FiatRate.SCALE + "})?");

    @Override
    public Map.Entry<FiatRate.Key, FiatRate> map(ResultSet rs, StatementContext ctx) throws SQLException {
        Sha256Hash txid = Sha256Hash.wrap(rs.getBytes("txid"));
        String currencyCode = rs.getString("currency");
        String rate = rs.getString("rate");
        int sourceOrdinal = rs.getInt("source");

        if(currencyCode == null || rate == null || !RATE_PATTERN.matcher(rate).matches()) {
            log.warn("Ignoring invalid fiat rate stored for transaction " + txid);
            return null;
        }

        //A source added by a later version is kept as an imported rate, so that the rate is not lost when it is next written
        FiatRate.Source[] sources = FiatRate.Source.values();
        FiatRate.Source source = sourceOrdinal >= 0 && sourceOrdinal < sources.length ? sources[sourceOrdinal] : FiatRate.Source.IMPORTED;

        try {
            return Map.entry(new FiatRate.Key(txid, Currency.getInstance(currencyCode)), new FiatRate(new BigDecimal(rate), source));
        } catch(IllegalArgumentException e) {
            log.warn("Ignoring invalid fiat rate stored for transaction " + txid);
            return null;
        }
    }
}
