package br.com.gastoradar;

import java.util.Locale;

/** Single source for known service identities, local marks, and official reference pages. */
final class BrandCatalog {
    private BrandCatalog() {}
    static final class Brand {
        final String id,name,category,imageSource,fallback;
        final int logo,color;
        Brand(String id,String name,String category,int logo,int color,String imageSource,String fallback){this.id=id;this.name=name;this.category=category;this.logo=logo;this.color=color;this.imageSource=imageSource;this.fallback=fallback;}
    }
    static Brand get(String serviceName){String id=key(serviceName);String display=serviceName==null||serviceName.trim().isEmpty()?"Serviço":serviceName.trim();int image=logo(id);return new Brand(id,display,category(display),image,color(id),image==0?"":"res/drawable/logo_"+id+".xml",fallback(id,display));}

    static final String[] POPULAR={"Netflix","Spotify","YouTube Premium"};
    static final String[] SERVICES={"Netflix","Spotify","YouTube Premium","Amazon Prime Video","Disney+","HBO Max","Apple Music","YouTube Music","Deezer","Google One","Microsoft 365","iCloud+","Crunchyroll","PlayStation Plus","Xbox Game Pass","Canva Pro","ChatGPT Plus","Google Drive"};

    static String key(String name){
        String n=normalize(name);
        if(n.contains("googleone"))return "googleone";
        if(n.contains("microsoft365")||n.contains("office365"))return "microsoft365";
        if(n.contains("netflix"))return "netflix";
        if(n.contains("spotify"))return "spotify";
        if(n.contains("youtubemusic"))return "youtubemusic";
        if(n.contains("youtube"))return "youtube";
        if(n.contains("primevideo")||n.contains("amazonprime")||n.equals("amazon"))return "amazon";
        if(n.contains("disney"))return "disney";
        if(n.contains("hbomax")||n.equals("max")||n.contains("maxstream"))return "max";
        if(n.contains("applemusic"))return "applemusic";
        if(n.contains("icloud"))return "icloud";
        if(n.contains("googledrive"))return "googledrive";
        if(n.contains("google"))return "google";
        if(n.contains("microsoft"))return "microsoft";
        if(n.contains("crunchyroll"))return "crunchyroll";
        if(n.contains("playstation"))return "playstation";
        if(n.contains("deezer"))return "deezer";
        if(n.contains("xbox"))return "xbox";
        if(n.contains("canva"))return "canva";
        if(n.contains("chatgpt")||n.contains("openai"))return "chatgpt";
        if(n.contains("apple"))return "apple";
        return "generic";
    }


    static String category(String name){
        String n=normalize(name);
        if(n.contains("youtubemusic")||n.contains("spotify")||n.contains("applemusic")||n.contains("deezer"))return "Música";
        if(n.contains("netflix")||n.contains("primevideo")||n.contains("amazonprime")||n.contains("disney")||n.contains("max")||n.contains("hbomax")||n.contains("crunchyroll")||n.contains("youtubepremium"))return "Streaming";
        if(n.contains("xbox")||n.contains("playstation"))return "Jogos";
        if(n.contains("googleone")||n.contains("icloud")||n.contains("googledrive"))return "Armazenamento";
        if(n.contains("microsoft")||n.contains("canva")||n.contains("chatgpt"))return "Produtividade";
        return "";
    }
    static String logoSource(String key){return logo(key)==0?"fallback: initials + brand color":"Simple Icons v16, local vector";}

    private static String normalize(String value){return value==null?"":value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]","");}
    static int logo(String key){switch(key){case "netflix":return R.drawable.logo_netflix;case "spotify":return R.drawable.logo_spotify;case "youtube":return R.drawable.logo_youtube;case "youtubemusic":return R.drawable.logo_youtubemusic;case "applemusic":return R.drawable.logo_applemusic;case "icloud":return R.drawable.logo_icloud;case "googledrive":return R.drawable.logo_googledrive;case "xbox":return R.drawable.logo_xbox;case "deezer":return R.drawable.logo_deezer;case "crunchyroll":return R.drawable.logo_crunchyroll;default:return 0;}}
    static int color(String key){switch(key){case "netflix":return 0xffe50914;case "spotify":return 0xff1db954;case "youtube":case "youtubemusic":return 0xffff0033;case "amazon":return 0xff232f3e;case "disney":return 0xff113ccf;case "apple":case "applemusic":return 0xfffa243c;case "icloud":return 0xff3693f3;case "google":return 0xff4285f4;case "googledrive":return 0xff4285f4;case "microsoft":return 0xff00a4ef;case "xbox":return 0xff107c10;case "max":return 0xff525252;case "crunchyroll":return 0xffff5e00;case "playstation":return 0xff0070d1;case "deezer":return 0xffa238ff;case "canva":return 0xff7d2ae8;case "chatgpt":return 0xff10a37f;default:return 0xff18b87a;}}
    static String fallback(String key,String name){String n=name==null?"":name.trim();if(n.isEmpty())return "•";return n.substring(0,1).toUpperCase(new Locale("pt","BR"));}
    static String home(String key){switch(key){case "netflix":return "https://www.netflix.com";case "spotify":return "https://open.spotify.com";case "youtube":return "https://www.youtube.com/premium";case "amazon":return "https://www.primevideo.com";case "disney":return "https://www.disneyplus.com/pt-br";case "max":return "https://www.max.com/br/pt";case "applemusic":return "https://music.apple.com/br";case "icloud":return "https://www.icloud.com/icloudplus";case "google":return "https://one.google.com/about/plans?hl=pt_BR";case "googledrive":return "https://drive.google.com";case "microsoft":return "https://www.microsoft.com/pt-br/microsoft-365";case "crunchyroll":return "https://www.crunchyroll.com/pt-br/premium";case "playstation":return "https://www.playstation.com/pt-br/ps-plus/";case "deezer":return "https://www.deezer.com/br/offers";case "xbox":return "https://www.xbox.com/pt-BR/xbox-game-pass";case "canva":return "https://www.canva.com/pt_br/pricing/";case "chatgpt":return "https://openai.com/chatgpt/pricing/";case "apple":return "https://www.apple.com/br/";default:return null;}}
    static String management(String key){switch(key){case "netflix":return "https://www.netflix.com/account";case "spotify":return "https://www.spotify.com/account/overview/";case "youtube":return "https://www.youtube.com/paid_memberships";case "google":return "https://play.google.com/store/account/subscriptions";case "googledrive":return "https://drive.google.com/drive";case "amazon":return "https://www.amazon.com.br/gp/video/settings";case "disney":return "https://www.disneyplus.com/account";default:return null;}}
    static String pricePage(String key){switch(key){case "netflix":return "https://help.netflix.com/pt/node/24926";case "spotify":return "https://www.spotify.com/br/premium/";case "youtube":return "https://www.youtube.com/premium";case "amazon":return "https://www.primevideo.com";case "disney":return "https://www.disneyplus.com/pt-br";case "max":return "https://www.max.com/br/pt";case "applemusic":return "https://www.apple.com/br/apple-music/";case "icloud":return "https://www.apple.com/br/icloud/";case "google":return "https://one.google.com/about/plans?hl=pt_BR";case "googledrive":return "https://one.google.com/about/plans?hl=pt_BR";case "microsoft":return "https://www.microsoft.com/pt-br/microsoft-365/buy/compare-all-microsoft-365-products";case "crunchyroll":return "https://www.crunchyroll.com/pt-br/premium";case "playstation":return "https://www.playstation.com/pt-br/ps-plus/";case "deezer":return "https://www.deezer.com/br/offers";case "xbox":return "https://www.xbox.com/pt-BR/xbox-game-pass";case "canva":return "https://www.canva.com/pt_br/pricing/";case "chatgpt":return "https://openai.com/chatgpt/pricing/";default:return home(key);}}
    /** No reviewed public read-only plan-price feed exists in this catalogue yet. */
    static boolean hasAutomaticPriceSource(String key){return OfficialPriceFeed.supports(key);}
}
