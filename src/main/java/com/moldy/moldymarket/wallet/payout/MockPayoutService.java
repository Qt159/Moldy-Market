package com.moldy.moldymarket.wallet.payout;

import com.moldy.moldymarket.wallet.entity.Withdrawal;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("!prod & (local | dev | test)")
@Slf4j
public class MockPayoutService implements PayoutService {

    @Override
    public PayoutResult initiatePayout(Withdrawal withdrawal) {
        log.info("Simulated payout for withdrawal {}", withdrawal.getId());
        return PayoutResult.SUCCESS;
    }
}
