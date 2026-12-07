package com.moldy.moldymarket.catalog;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CatalogService {
    private static final int MINIMUM_ASK_SAMPLES = 5;
    private static final int MAX_SOURCE_LINKS = 5;

    private final JdbcClient jdbcClient;

    public List<Variant> variants(UUID categoryId) {
        return jdbcClient.sql("""
                SELECT v.variant_key, v.brand, v.model, v.storage
                FROM catalog_variants v
                JOIN categories c ON c.id = v.category_id
                WHERE v.category_id = :categoryId AND c.status = 'ACTIVE'
                ORDER BY v.brand, v.model,
                         CASE WHEN v.storage LIKE '% TB' THEN 1024 ELSE 1 END
                             * split_part(v.storage, ' ', 1)::integer
                """)
                .param("categoryId", categoryId)
                .query((rs, row) -> new Variant(rs.getString("variant_key"), rs.getString("brand"),
                        rs.getString("model"), rs.getString("storage")))
                .list();
    }

    public void validateVariant(UUID categoryId, String key) {
        boolean exists = jdbcClient.sql("""
                SELECT EXISTS (SELECT 1 FROM catalog_variants
                               WHERE category_id = :categoryId AND variant_key = :key)
                """)
                .param("categoryId", categoryId)
                .param("key", key)
                .query(Boolean.class)
                .single();
        if (!exists) throw new AppException(ErrorCode.PRODUCT_CATALOG_VARIANT_INVALID);
    }

    public List<PriceReference> priceReferences(String key) {
        List<Observation> observations = jdbcClient.sql("""
                WITH latest AS (
                    SELECT DISTINCT ON (o.source_listing_id) o.*
                    FROM catalog_price_observations o
                    WHERE o.source = 'CHOTOT'
                      AND o.observed_at BETWEEN now() - interval '30 days' AND now()
                    ORDER BY o.source_listing_id, o.observed_at DESC
                )
                SELECT l.price_vnd, l.observed_at, l.source_url
                FROM latest l
                JOIN catalog_variants v ON v.variant_key = l.variant_key
                JOIN categories c ON c.id = v.category_id
                WHERE l.variant_key = :key AND l.condition = 'USED'
                  AND l.price_kind = 'MARKETPLACE_ASK' AND c.status = 'ACTIVE'
                ORDER BY l.observed_at DESC, l.source_listing_id
                """)
                .param("key", key)
                .query((rs, row) -> new Observation(rs.getLong("price_vnd"),
                        rs.getTimestamp("observed_at").toInstant(), rs.getString("source_url")))
                .list();
        int count = observations.size();
        if (count < MINIMUM_ASK_SAMPLES) return List.of();

        List<Long> prices = observations.stream().map(Observation::priceVnd).sorted().toList();
        BigDecimal median = BigDecimal.valueOf(prices.get((count - 1) / 2))
                .add(BigDecimal.valueOf(prices.get(count / 2)))
                .divide(BigDecimal.valueOf(2), 0, RoundingMode.HALF_UP);
        return List.of(new PriceReference("CHOTOT", "MARKETPLACE_ASK", "USED", count, median.longValueExact(),
                observations.get(0).observedAt(), observations.stream().limit(MAX_SOURCE_LINKS).toList()));
    }

    public record Variant(String key, String brand, String model, String storage) {}

    public record PriceReference(String source, String kind, String condition, int sampleCount, long medianPriceVnd,
                                 Instant observedAt, List<Observation> samples) {}

    public record Observation(long priceVnd, Instant observedAt, String url) {}
}
