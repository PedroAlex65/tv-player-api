package br.com.tvplayer.store;

import br.com.tvplayer.model.Channel;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class ChannelStore {

    private final Map<Long, Channel> channels = new ConcurrentHashMap<>();

    private final AtomicLong idGenerator = new AtomicLong(1);

    public void saveAll(List<Channel> newChannels) {
        channels.clear();
        if (newChannels == null) {
            return;
        }
        for (Channel channel : newChannels) {
            if (channel.getId() == null) {
                channel.setId(idGenerator.getAndIncrement());
            }
            channels.put(channel.getId(), channel);
        }

    }

    public List<Channel> findAll() {
        return new ArrayList<>(channels.values());
    }

    public Optional<Channel> findById(Long id) {
        return Optional.ofNullable(channels.get(id));
    }

    public void clear() {
        channels.clear();
        idGenerator.set(1);
    }


}
