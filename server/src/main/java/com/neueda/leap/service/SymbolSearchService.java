package com.neueda.leap.service;

import com.neueda.leap.model.Company;
import com.neueda.leap.repository.CompanyRepository;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/** Ranks the tracked-symbol registry: exact symbol, symbol prefix, name prefix, then contains. */
@Service
public class SymbolSearchService {

    public static final int MAX_QUERY_LENGTH = 40;
    public static final int MAX_LIMIT = 10;

    public record Result(String symbol, String name, String type, String exchange) {}

    private final CompanyRepository companies;

    public SymbolSearchService(CompanyRepository companies) {
        this.companies = companies;
    }

    public List<Result> search(String query, int limit) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty() || needle.length() > MAX_QUERY_LENGTH) return List.of();
        int size = Math.max(1, Math.min(limit, MAX_LIMIT));
        return companies.findAllByOrderBySymbol().stream()
                .filter(company -> rank(company, needle) < 4)
                .sorted(Comparator.comparingInt((Company company) -> rank(company, needle))
                        .thenComparing(Company::getSymbol))
                .limit(size)
                .map(company -> new Result(company.getSymbol(), company.getName(), company.getType(), company.getExchange()))
                .toList();
    }

    private static int rank(Company company, String needle) {
        String symbol = company.getSymbol().toLowerCase(Locale.ROOT);
        String name = company.getName() == null ? "" : company.getName().toLowerCase(Locale.ROOT);
        if (symbol.equals(needle)) return 0;
        if (symbol.startsWith(needle)) return 1;
        if (name.startsWith(needle)) return 2;
        if (symbol.contains(needle) || name.contains(needle)) return 3;
        return 4;
    }
}
