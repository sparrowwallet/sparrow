package com.sparrowwallet.sparrow.control;

import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class WalletNameDialogTest {
    private static final LocalDate FILE_DATE = LocalDate.of(2022, 5, 10);

    @Test
    public void dateNotAskedForIsKept() {
        Wallet wallet = wallet(FILE_DATE, 700000);
        new WalletNameDialog.NameAndBirthDate("wallet", null).applyBirthDate(wallet);
        assertEquals(date(FILE_DATE), wallet.getBirthDate());
        assertEquals(700000, wallet.getBirthHeight());
    }

    @Test
    public void unchangedDateKeepsHeight() {
        Wallet wallet = wallet(FILE_DATE, 700000);
        Wallet account = addAccount(wallet, null, 700000);
        new WalletNameDialog.NameAndBirthDate("wallet", FILE_DATE).applyBirthDate(wallet);
        assertEquals(700000, wallet.getBirthHeight());
        assertEquals(700000, account.getBirthHeight());
        assertNull(account.getBirthDate());
    }

    @Test
    public void changedDateIsScannedFromInAccounts() {
        LocalDate entered = LocalDate.of(2020, 1, 1);
        Wallet wallet = wallet(FILE_DATE, 700000);
        Wallet account = addAccount(wallet, null, 700000);
        Wallet laterAccount = addAccount(wallet, LocalDate.of(2023, 1, 1), null);
        Wallet earlierAccount = addAccount(wallet, LocalDate.of(2019, 1, 1), null);
        new WalletNameDialog.NameAndBirthDate("wallet", entered).applyBirthDate(wallet);

        int scanStart = (int)(date(entered).getTime() / 1000);
        assertEquals(scanStart, wallet.getNeededScanStart());
        assertEquals(scanStart, account.getNeededScanStart());
        assertEquals(scanStart, laterAccount.getNeededScanStart());
        //Its own is earlier
        assertEquals(date(LocalDate.of(2019, 1, 1)), earlierAccount.getBirthDate());
    }

    private static Wallet wallet(LocalDate birthDate, Integer birthHeight) {
        Wallet wallet = new Wallet("wallet", PolicyType.SINGLE_SP, ScriptType.P2TR, birthDate == null ? null : date(birthDate));
        wallet.setBirthHeight(birthHeight);

        return wallet;
    }

    private static Wallet addAccount(Wallet wallet, LocalDate birthDate, Integer birthHeight) {
        Wallet account = wallet(birthDate, birthHeight);
        account.setMasterWallet(wallet);
        wallet.getChildWallets().add(account);

        return account;
    }

    private static Date date(LocalDate localDate) {
        return Date.from(localDate.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant());
    }
}
