package br.com.tvplayer.model;

import lombok.*;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Channel {

    private Long id;
    private String name;
    private String logo;
    private String streamUrl;
    private String category;
    private boolean favorite;


}
