package com.neueda.leap.assistant;

import com.neueda.leap.assistant.EntityExtractor.Entities;
import com.neueda.leap.assistant.FinancialData.Chart;
import com.neueda.leap.assistant.IntentClassifier.Intent;
import com.neueda.leap.model.User;
import java.util.List;
import java.util.Map;

/** One read-only handler per supported intent. Handlers compute facts in Java; wording lives in {@link ResponseGenerator}. */
public interface QueryHandler {

    record Request(User user, Entities entities, String text) {}

    record Source(String name, String asOf) {}

    /** Either computed {@code facts} or a user-facing {@code error} explaining why nothing could be computed. */
    record Result(Intent intent, Map<String, Object> facts, List<Source> sources, Chart chart, String error) {
        static Result fail(Intent intent, String error) {
            return new Result(intent, Map.of(), List.of(), null, error);
        }
    }

    Intent intent();

    Result handle(Request request);
}
