package online.yudream.plugin.qqrobot.application.service;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.Base64;
import javax.imageio.ImageIO;

record SkinViews(String head, String body, String views) {
    static final SkinViews EMPTY = new SkinViews("", "", "");
    static final SkinViews SAMPLE = sample();
    private static SkinViews sample() {
        try (var in = SkinViews.class.getResourceAsStream("/preview-steve.png")) {
            return in == null ? EMPTY : from(ImageIO.read(in), false);
        } catch (IOException ignored) { return EMPTY; }
    }

    static SkinViews decode(String uri, boolean slim) {
        String prefix = "data:image/png;base64,";
        if (uri == null || !uri.startsWith(prefix) || uri.length() > 140000) return EMPTY;
        try {
            byte[] bytes = Base64.getDecoder().decode(uri.substring(prefix.length()));
            if (bytes.length < 24) return EMPTY;
            var header = java.nio.ByteBuffer.wrap(bytes);
            int w = header.getInt(16), h = header.getInt(20);
            if (header.getLong(0) != 0x89504E470D0A1A0AL || (w != 64 && w != 128) || (h != w && h != w/2)) return EMPTY;
            return from(ImageIO.read(new ByteArrayInputStream(bytes)), slim);
        } catch (IOException | IllegalArgumentException invalid) { return EMPTY; }
    }

    private static SkinViews from(BufferedImage skin, boolean slim) throws IOException {
        if (skin == null) return EMPTY;
        var image = new BufferedImage(128, 68, BufferedImage.TYPE_INT_ARGB);
        for (int side = 0; side < 2; side++) {
            boolean back = side == 1, modern = skin.getWidth() == skin.getHeight();
            int arm = modern && slim ? 3 : 4;
            Graphics2D g = image.createGraphics();
            g.translate(back ? 86 : 6, 2);
            part(g,skin,4,0,8,8,back?24:8,8,false,false);
            part(g,skin,4,0,8,8,back?56:40,8,true,false);
            part(g,skin,4,8,8,12,back?32:20,20,false,false);
            if (modern) part(g,skin,4,8,8,12,back?32:20,36,true,false);
            for (int limb=0;limb<2;limb++) {
                boolean left=limb==1, far=left!=back, mirror=left&&!modern;
                int ax=far?12:4-arm, lx=far?8:4;
                int au=left&&modern?36:44, lu=left&&modern?20:4, v=left&&modern?52:20;
                int armOffset=back?arm+4:0, legOffset=back?8:0;
                part(g,skin,ax,8,arm,12,au+armOffset,v,false,mirror);
                part(g,skin,lx,20,4,12,lu+legOffset,v,false,mirror);
                if (modern) {
                    part(g,skin,ax,8,arm,12,(left?52:44)+armOffset,left?52:36,true,false);
                    part(g,skin,lx,20,4,12,4+legOffset,left?52:36,true,false);
                }
            }
            g.dispose();
        }
        return new SkinViews(png(image.getSubimage(13,1,18,18)), png(image.getSubimage(4,0,36,68)), png(image));
    }

    private static void part(Graphics2D g,BufferedImage skin,int x,int y,int w,int h,int u,int v,boolean outer,boolean flip) {
        int scale=skin.getWidth()/64, margin=outer?1:0;
        int u1=(flip?u+w:u)*scale, u2=(flip?u:u+w)*scale;
        g.drawImage(skin,x*2-margin,y*2-margin,(x+w)*2+margin,(y+h)*2+margin,u1,v*scale,u2,(v+h)*scale,null);
    }

    private static String png(BufferedImage image) throws IOException {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image,"png",bytes);
        return "data:image/png;base64,"+Base64.getEncoder().encodeToString(bytes.toByteArray());
    }
}
