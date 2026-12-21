package br.com.tvplayer.parser;

import br.com.tvplayer.model.Channel;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class M3uParser {

    public List<Channel> parse(String content) {
        if (content == null || content.isBlank()) {
            return List.of();
        }

        List<Channel> channels = new ArrayList<>();
        String pendingExtInf = null;

        for (String rawLine : content.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }

            if (line.startsWith("#EXTINF:")) {
                pendingExtInf = line;
                continue;
            }

            if (line.startsWith("#")) {
                continue;
            }

            if (pendingExtInf != null && isValidStreamUrl(line)) {
                channels.add(buildChannel(pendingExtInf, line));
                pendingExtInf = null;
            }
        }

        return channels;
    }

    private Channel buildChannel(String extInf, String streamUrl) {
        String logo = extractAttribute(extInf, "tvg-logo");
        String category = extractAttribute(extInf, "group-title");
        if (category == null || category.isBlank()) {
            category = "Sem categoria";
        }
        String name = extractName(extInf);

        return Channel.builder()
                .name(name)
                .logo(logo)
                .category(category)
                .streamUrl(streamUrl)
                .favorite(false)
                .build();
    }

    private String extractAttribute(String line, String attrName) {
        String key = attrName + "=\"";
        int start = line.indexOf(key);
        if (start == -1) {
            return null;
        }
        int valueStart = start + key.length();
        int valueEnd = line.indexOf('"', valueStart);
        if (valueEnd == -1) {
            return null;
        }
        return line.substring(valueStart, valueEnd).trim();
    }

    private String extractName(String line) {
        int commaIndex = line.lastIndexOf(',');
        if (commaIndex == -1 || commaIndex == line.length() - 1) {
            return "Canal sem nome";
        }
        return line.substring(commaIndex + 1).trim();
    }

    private boolean isValidStreamUrl(String url) {
        return url.startsWith("http://") || url.startsWith("https://");
    }
}
