package br.com.tvplayer.exception;

public class ChannelNotFoundException extends RuntimeException {
    public ChannelNotFoundException(Long id) {
        super("Canal não encontrado: " + id);
    }
}
