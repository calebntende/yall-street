package com.neueda.leap.controller;

import com.neueda.leap.service.SymbolSearchService;
import com.neueda.leap.service.SymbolSearchService.Result;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/yall/search")
public class SearchController {

    private final SymbolSearchService search;

    public SearchController(SymbolSearchService search) {
        this.search = search;
    }

    @GetMapping
    public List<Result> search(@RequestParam("q") String query, @RequestParam(defaultValue = "8") int limit) {
        if (query.length() > SymbolSearchService.MAX_QUERY_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Query too long");
        }
        return search.search(query, limit);
    }
}
