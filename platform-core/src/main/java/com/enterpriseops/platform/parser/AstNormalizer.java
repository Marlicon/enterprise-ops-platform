package com.enterpriseops.platform.parser;

import net.sf.jsqlparser.statement.Statement;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Component
public class AstNormalizer {

    public String normalize(Statement statement) {
        return Stream.of(statement.toString()
                        .toLowerCase(Locale.ROOT)
                        .replaceAll("--.*?(\\r?\\n|$)", " ")
                        .replaceAll("/\\*.*?\\*/", " ")
                        .split("\\s+"))
                .filter(token -> !token.isBlank())
                .collect(Collectors.joining(" "));
    }
}
