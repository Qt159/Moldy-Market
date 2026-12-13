package com.moldy.moldymarket.wallet.payout;

import com.moldy.moldymarket.wallet.entity.Withdrawal;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("prod | !(local | dev | test)")
public class ManualPayoutService implements PayoutService {
    @Override
    public boolean isManualOnly() { return true; }

    @Override
    public PayoutResult initiatePayout(Withdrawal withdrawal) {
        throw new IllegalStateException("Automated payout is disabled");
    }
}
