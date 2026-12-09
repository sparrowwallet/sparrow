package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.statement.SqlBatch;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public interface FiatRateDao {
    @SqlQuery("select txid, currency, rate, source from fiatRate")
    @RegisterRowMapper(FiatRateMapper.class)
    List<Map.Entry<FiatRate.Key, FiatRate>> getEntries();

    @SqlBatch("insert into fiatRate (txid, currency, rate, source) values (?, ?, ?, ?)")
    void insertFiatRates(List<byte[]> txids, List<String> currencies, List<String> rates, List<Integer> sources);

    @SqlUpdate("merge into fiatRate (txid, currency, rate, source) key (txid, currency) values (?, ?, ?, ?)")
    void mergeFiatRate(byte[] txid, String currency, String rate, int source);

    @SqlUpdate("delete from fiatRate where txid = ? and currency = ?")
    void delete(byte[] txid, String currency);

    @SqlUpdate("delete from fiatRate")
    void clear();

    default Map<FiatRate.Key, FiatRate> getAll() {
        Map<FiatRate.Key, FiatRate> fiatRates = new HashMap<>();
        for(Map.Entry<FiatRate.Key, FiatRate> entry : getEntries()) {
            //A row that could not have been written by this application has no entry
            if(entry != null) {
                fiatRates.put(entry.getKey(), entry.getValue());
            }
        }

        return fiatRates;
    }

    default void addOrUpdate(FiatRate.Key key, FiatRate fiatRate) {
        if(fiatRate == null) {
            delete(key.txid().getBytes(), key.currency().getCurrencyCode());
        } else {
            mergeFiatRate(key.txid().getBytes(), key.currency().getCurrencyCode(), fiatRate.rate().toPlainString(), fiatRate.source().ordinal());
        }
    }

    default void clearAndAddAll(Wallet wallet) {
        clear();

        //The fiat rates of an account or a nested wallet are those of its master wallet, and are stored there only
        if(wallet.isMasterWallet()) {
            List<byte[]> txids = new ArrayList<>();
            List<String> currencies = new ArrayList<>();
            List<String> rates = new ArrayList<>();
            List<Integer> sources = new ArrayList<>();
            for(Map.Entry<FiatRate.Key, FiatRate> entry : new HashMap<>(wallet.getFiatRates()).entrySet()) {
                txids.add(entry.getKey().txid().getBytes());
                currencies.add(entry.getKey().currency().getCurrencyCode());
                rates.add(entry.getValue().rate().toPlainString());
                sources.add(entry.getValue().source().ordinal());
            }

            if(!txids.isEmpty()) {
                insertFiatRates(txids, currencies, rates, sources);
            }
        }
    }
}
