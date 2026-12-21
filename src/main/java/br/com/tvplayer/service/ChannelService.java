package br.com.tvplayer.service;

import br.com.tvplayer.exception.ChannelNotFoundException;
import br.com.tvplayer.model.Channel;
import br.com.tvplayer.parser.M3uParser;
import br.com.tvplayer.store.ChannelStore;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

@Service
public class ChannelService {

    private final M3uParser m3uParser;
    private final ChannelStore channelStore;

    public ChannelService(M3uParser m3uParser, ChannelStore channelStore) {
        this.m3uParser = m3uParser;
        this.channelStore = channelStore;
    }

    public List<Channel> importM3u(String content) {
        List<Channel> parsed = m3uParser.parse(content);
        channelStore.saveAll(parsed);
        return channelStore.findAll();
    }

    public List<Channel> findAll(String category, String search) {
        return channelStore.findAll().stream().filter(channel -> category == null || category.isBlank() || (channel.getCategory() != null && channel.getCategory().toLowerCase(Locale.ROOT).contains(category.trim().toLowerCase(Locale.ROOT)))).filter(channel -> search == null || search.isBlank() || (channel.getName() != null && channel.getName().toLowerCase(Locale.ROOT).contains(search.trim().toLowerCase(Locale.ROOT)))).toList();
    }

    public Channel toggleFavorite(Long id) {
        Channel channel = channelStore.findById(id).orElseThrow(() -> new ChannelNotFoundException(id));
        channel.setFavorite(!channel.isFavorite());
        return channel;
    }

    public void clear() {
        channelStore.clear();
    }
}
