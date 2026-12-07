package com.moldy.moldymarket.wallet.payout;


import com.moldy.moldymarket.wallet.entity.Withdrawal;

public interface PayoutService {
    default boolean isManualOnly() { return false; }
    PayoutResult initiatePayout(Withdrawal withdrawal);
}
