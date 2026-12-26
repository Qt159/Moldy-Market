package com.moldy.moldymarket.wallet.mapper;

import com.moldy.moldymarket.order.repository.OrderFundsRepository.SellerBalances;
import com.moldy.moldymarket.wallet.dto.response.WalletResponse;
import com.moldy.moldymarket.wallet.entity.Wallet;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface WalletMapper {
    @Mapping(target = "heldBalance", source = "balances.heldBalance")
    @Mapping(target = "pendingSettlementBalance", source = "balances.pendingSettlementBalance")
    WalletResponse toWalletResponse(Wallet wallet, SellerBalances balances);
}
