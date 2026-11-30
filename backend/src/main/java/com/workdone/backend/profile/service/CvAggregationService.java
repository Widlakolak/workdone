package com.workdone.backend.profile.service;

import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.profile.parser.CvDocumentParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.stream.Collectors;

/**
 * Ten serwis przetrząsa mój folder z CV i łączy wszystko w jedną wielką "ścianę tekstu".
 * Przydatne, jak mam osobne CV po polsku, angielsku i np. profil z LinkedIna w PDF.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CvAggregationService {

    private final WorkDoneProperties properties;
    private final CvDocumentParser parser;

    public String buildMergedProfile() {
        String directory = properties.profile().inputDirectory();
        if (directory == null || directory.isBlank()) {
            return "";
        }
        Path basePath = Path.of(directory);

        if (Files.notExists(basePath)) {
            log.debug("Profile input directory is unavailable.");
            return "";
        }

        try (var files = Files.walk(basePath)) {
            return files
                    .filter(path -> {
                        String fileName = path.getFileName().toString();
                        // Ignorujemy foldery, ukryte pliki (zaczynające się od kropki) 
                        // oraz pliki tymczasowe generowane przez systemy/NAS
                        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                                && !fileName.startsWith(".") 
                                && !path.toString().contains("@")
                                && (fileName.endsWith(".pdf") || fileName.endsWith(".docx") || fileName.endsWith(".txt"));
                    })
                    .map(path -> {
                        try {
                            return parser.extractText(path);
                        } catch (Exception e) {
                            log.warn("Profile document skipped ({})", e.getClass().getSimpleName());
                            return ""; // Pomijamy uszkodzone pliki zamiast wrzucać błąd do tekstu profilu
                        }
                    })
                    .filter(text -> !text.isBlank())
                    .collect(Collectors.joining("\n\n---\n\n"));
        } catch (IOException e) {
            throw new RuntimeException("Nie można odczytać katalogu CV", e);
        }
    }
}
