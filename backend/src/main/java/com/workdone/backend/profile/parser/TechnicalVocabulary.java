package com.workdone.backend.profile.parser;

import com.workdone.backend.profile.domain.CandidateFact.Context;
import com.workdone.backend.profile.domain.CandidateFact.Skill;
import com.workdone.backend.profile.domain.CandidateFact.SkillCategory;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.workdone.backend.profile.domain.CandidateFact.SkillCategory.*;

/** Parser version 2 vocabulary. Put the canonical name first in each alias group. */
final class TechnicalVocabulary {
    private static final Map<String, Technology> LABELS = labels();
    private static final Pattern MENTIONS = Pattern.compile("(?iuU)(?<![\\p{L}\\p{N}_])(?:"
            + LABELS.keySet().stream().filter(key -> !key.equals("js") && !key.equals("ts"))
            .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
            .map(key -> Arrays.stream(key.split(" ")).map(Pattern::quote).collect(Collectors.joining("\\s+")))
            .collect(Collectors.joining("|")) + ")(?![\\p{L}\\p{N}_])");

    private TechnicalVocabulary() {}

    static List<Skill> mentions(String line, Context context, boolean skillList) {
        String text = Normalizer.normalize(line, Normalizer.Form.NFKC);
        var matches = new ArrayList<Skill>();
        var matcher = MENTIONS.matcher(text);
        // Only retain matched labels, never surrounding prose, addresses or link targets.
        if (text.contains("@") || text.matches("(?is).*(?:https?://|www\\.).*")) return List.of();
        while (matcher.find()) matches.add(skill(matcher.group(), context));
        if (skillList) {
            for (String token : text.split("[,;|/\\t]")) {
                if (token.strip().matches("(?i)js|ts")) matches.add(skill(token.strip(), context));
            }
        }
        return matches;
    }

    private static Skill skill(String label, Context context) {
        label = label.replaceAll("(?U)\\s+", " ");
        var technology = LABELS.get(label.toLowerCase(Locale.ROOT));
        return new Skill(technology.name(), List.of(label), technology.category(), context, null, null);
    }

    private record Technology(String name, SkillCategory category) {}

    private static Map<String, Technology> labels() {
        var labels = new HashMap<String, Technology>();
        register(labels, LANGUAGE, "java|java 8|java 11|java 17|java 21|java 25", "kotlin", "scala", "groovy",
                "python", "javascript|js", "typescript|ts", "bash", "c++", "c#");
        register(labels, FRAMEWORK, "spring", "spring boot|spring-boot|springboot", "spring security", "spring data jpa",
                "hibernate", "react|react.js|reactjs", "angular", "vue|vue.js", "node.js|nodejs", "quarkus", "micronaut");
        register(labels, DATABASE, "sql", "postgresql|postgres|postgres sql|psql", "mysql", "mariadb",
                "sql server|mssql", "sqlite", "h2", "redis", "mongodb", "elasticsearch");
        register(labels, METHOD, "rest|rest api|restful", "openapi", "graphql", "soap", "ci/cd", "tdd");
        register(labels, TOOL, "maven|apache maven", "gradle", "git", "github actions", "gitlab ci", "jenkins",
                "docker", "docker compose|docker-compose", "kubernetes|k8s", "linux", "terraform", "ansible",
                "junit|junit 5|junit5", "mockito", "selenium", "playwright", "cypress", "testcontainers", "postman", "swagger",
                "aws|amazon web services", "azure|microsoft azure", "gcp|google cloud platform", "kafka|apache kafka", "rabbitmq",
                "excel|microsoft excel|ms excel", "power bi|powerbi", "tableau", "salesforce", "power automate", "sap", "jira");
        register(labels, OTHER, "jvm", "jpa", "jdbc", "html|html5", "css|css3", "xml", "json", "yaml|yml");
        return Map.copyOf(labels);
    }

    private static void register(Map<String, Technology> labels, SkillCategory category, String... groups) {
        for (String group : groups) {
            String[] aliases = group.split("\\|");
            var technology = new Technology(aliases[0], category);
            for (String alias : aliases) {
                if (labels.putIfAbsent(alias, technology) != null) throw new IllegalStateException("Duplicate technical alias");
            }
        }
    }
}
