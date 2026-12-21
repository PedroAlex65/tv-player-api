package br.com.tvplayer.controller;

import br.com.tvplayer.model.Channel;
import br.com.tvplayer.service.ChannelService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/channels")
public class ChannelController {

    private final ChannelService channelService;

    public ChannelController(ChannelService channelService) {
        this.channelService = channelService;
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<List<Channel>> importM3u(@RequestParam("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        String content = new String(file.getBytes(), StandardCharsets.UTF_8);
        List<Channel> imported = channelService.importM3u(content);
        return ResponseEntity.ok(imported);
    }

    @GetMapping
    public ResponseEntity<List<Channel>> listChannels(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String search
    ) {
        return ResponseEntity.ok(channelService.findAll(category, search));
    }

    @PatchMapping("/{id}/favorite")
    public ResponseEntity<Channel> toggleFavorite(@PathVariable Long id) {
        return ResponseEntity.ok(channelService.toggleFavorite(id));
    }

    @DeleteMapping
    public ResponseEntity<Void> clearChannels() {
        channelService.clear();
        return ResponseEntity.noContent().build();
    }
}
