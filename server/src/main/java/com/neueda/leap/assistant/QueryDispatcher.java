package com.neueda.leap.assistant;

import com.neueda.leap.assistant.EntityExtractor.Entities;
import com.neueda.leap.assistant.FinancialData.Chart;
import com.neueda.leap.assistant.IntentClassifier.Intent;
import com.neueda.leap.model.User;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Runs the pipeline (extract, classify, handle, respond) and keeps a short per-user context for follow-up questions. */
@Service
public class QueryDispatcher {

    public record Reply(String answer, Chart chart, List<QueryHandler.Source> sources, List<String> followUps, String intent, String generatedAt) {}

    private record Context(Intent intent, List<String> symbols, String range, Instant at) {}

    static final Duration CONTEXT_TTL = Duration.ofMinutes(30);
    private static final int MAX_CONTEXTS = 1_000;
    private static final Pattern FOLLOW_UP = Pattern.compile("\\b(what about|how about|and|also|same|it|that|them|those|these|instead|over)\\b");

    private final EntityExtractor extractor;
    private final IntentClassifier classifier;
    private final PythonInsightsClient pythonInsightsClient;
    private final ResponseGenerator generator;
    private final Map<Intent, QueryHandler> handlers = new EnumMap<>(Intent.class);
    private final Map<Long, Context> contexts = new ConcurrentHashMap<>();
    private final Clock clock;

    @Autowired
    public QueryDispatcher(EntityExtractor extractor, IntentClassifier classifier, ResponseGenerator generator,
            List<QueryHandler> handlerList, Clock clock, PythonInsightsClient pythonInsightsClient) {
        this.extractor = extractor;
        this.classifier = classifier;
        this.generator = generator;
        this.clock = clock;
        this.pythonInsightsClient = pythonInsightsClient;
        handlerList.forEach(h -> handlers.put(h.intent(), h));
    }

    public QueryDispatcher(EntityExtractor extractor, IntentClassifier classifier, ResponseGenerator generator,
            List<QueryHandler> handlerList, Clock clock) {
        this(extractor, classifier, generator, handlerList, clock, null);
    }

    public Reply query(String message, User user) {
        Instant now = clock.instant();
        Entities entities = extractor.extract(message);
        Intent intent = classify(message, entities);
        Context previous = fresh(contexts.get(user.getId()), now);

        if (previous != null && followsUp(message, entities, intent)) {
            if (intent == Intent.UNKNOWN) intent = previous.intent();
            if (entities.symbols().isEmpty() && (intent == Intent.STOCK_HISTORY || intent == Intent.STOCK_COMPARISON)) {
                entities = new Entities(previous.symbols(), entities.benchmark(), entities.range(), entities.rangeExplicit(), entities.approximate(), entities.daily());
            }
            if (!entities.rangeExplicit() && previous.range() != null && intent != Intent.GLOSSARY) {
                entities = new Entities(entities.symbols(), entities.benchmark(), previous.range(), false, false, entities.daily());
            }
            // Re-classify when the carried-over symbols turn "compare them" into a comparison.
            if (intent == Intent.STOCK_HISTORY && entities.symbols().size() >= 2) intent = Intent.STOCK_COMPARISON;
        }

        QueryHandler handler = handlers.get(intent);
        if (handler == null) {
            return new Reply(ResponseGenerator.UNSUPPORTED, null, List.of(), generator.followUps(Intent.UNKNOWN), Intent.UNKNOWN.name(), now.toString());
        }
        QueryHandler.Result result = handler.handle(new QueryHandler.Request(user, entities, message));
        if (result.error() == null) remember(user.getId(), new Context(intent, entities.symbols(), entities.range(), now), now);
        return new Reply(generator.answer(result, entities), result.chart(), result.sources(), generator.followUps(intent), intent.name(), now.toString());
    }

    private Intent classify(String message, Entities entities) {
        Intent javaIntent = classifier.classify(message, entities).intent();
        if (javaIntent != Intent.UNKNOWN || pythonInsightsClient == null) return javaIntent;
        return pythonInsightsClient.classifyIntent(message)
                .filter(result -> result.intent() != Intent.UNKNOWN && result.confidence() >= 0.75)
                .map(PythonInsightsClient.Classification::intent)
                .orElse(javaIntent);
    }

    /** A message continues the conversation when it is not self-contained: no clear intent, or a bare symbol/range/pronoun. */
    private static boolean followsUp(String message, Entities e, Intent intent) {
        boolean short_ = message.trim().split("\\s+").length <= 6;
        return intent == Intent.UNKNOWN && (!e.symbols().isEmpty() || e.rangeExplicit() || e.benchmark() != null || FOLLOW_UP.matcher(message.toLowerCase(Locale.ROOT)).find())
                || short_ && FOLLOW_UP.matcher(message.toLowerCase(Locale.ROOT)).find() && e.symbols().isEmpty() && (intent == Intent.STOCK_HISTORY || intent == Intent.STOCK_COMPARISON);
    }

    private Context fresh(Context c, Instant now) {
        return c != null && c.at().plus(CONTEXT_TTL).isAfter(now) ? c : null;
    }

    private void remember(Long userId, Context context, Instant now) {
        if (contexts.size() >= MAX_CONTEXTS) contexts.values().removeIf(c -> fresh(c, now) == null);
        contexts.put(userId, context);
    }
}
