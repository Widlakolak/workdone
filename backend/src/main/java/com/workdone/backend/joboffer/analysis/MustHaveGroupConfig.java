package com.workdone.backend.joboffer.analysis;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class MustHaveGroupConfig {

    public List<MustHaveGroup> groups() {
        List<MustHaveGroup> allGroups = new ArrayList<>();

        // Moja baza - jak nie ma Javy/Kotlina, to w ogóle nie patrzę na ofertę
        allGroups.add(new MustHaveGroup("language", List.of(
                "java", "java 17", "java 21", "jdk", "jre", "kotlin"
        ), true));

        // Spring to mus - bez tego nie ruszam projektów backendowych
        allGroups.add(new MustHaveGroup("framework", List.of(
                "spring", "spring boot", "springboot", "spring-boot",
                "spring mvc", "spring security", "spring data"
        ), true));

        // Bazy danych są ważne, ale mogę się douczyć konkretnej, więc to nie jest twardy wymóg
        allGroups.add(new MustHaveGroup("database", List.of(
                "sql", "postgres", "postgresql", "mysql", "oracle",
                "elasticsearch", "hibernate", "jpa"
        ), false));

        return allGroups;
    }

    public int minGroupsToPass() {
        // Dynamiczny próg: im więcej mam grup zdefiniowanych, tym więcej wymagam od oferty
        int totalGroups = groups().size();
        return totalGroups >= 4 ? 3 : 2;
    }
}
