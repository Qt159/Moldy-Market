package com.moldy.moldymarket.catalog;

import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.catalog.CatalogService.PriceReference;
import com.moldy.moldymarket.catalog.CatalogService.Variant;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/catalog/variants")
@RequiredArgsConstructor
public class CatalogController {
    private final CatalogService catalog;

    @GetMapping
    public ApiResponse<List<Variant>> variants(@RequestParam UUID categoryId) {
        return ApiResponse.success("Catalog variants retrieved", catalog.variants(categoryId));
    }

    @GetMapping("/{key}/price-references")
    public ApiResponse<List<PriceReference>> priceReferences(@PathVariable String key) {
        return ApiResponse.success("Catalog price references retrieved", catalog.priceReferences(key));
    }
}
