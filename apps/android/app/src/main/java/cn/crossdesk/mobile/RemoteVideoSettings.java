package cn.crossdesk.mobile;

import org.json.JSONObject;

/** Same request/acknowledgement and rollback rules as the iOS controller. */
final class RemoteVideoSettings {
    static String[] preferences(){return new String[]{L10n.tr("帧率优先"),L10n.tr("画质优先"),L10n.tr("平衡")};}
    static String[] details(){return new String[]{
        L10n.tr("优先保持画面流畅，带宽或编码压力较大时会更积极地降低分辨率。"),
        L10n.tr("始终保持较高分辨率，带宽不足时通过降低帧率来保证画面清晰度。"),
        L10n.tr("兼顾清晰度和流畅度，只在持续压力下逐步降低分辨率。")};}
    static boolean validFrameRate(long rate) {
        return rate == 30 || rate == 60 || rate == 120 || rate == 144;
    }
    static final class Values {
        final int quality,frameRate,preference,maxBitrateBps;
        Values(int quality,int frameRate,int preference){this(quality,frameRate,preference,0);}
        Values(int quality,int frameRate,int preference,int maxBitrateBps){this.quality=quality;this.frameRate=frameRate;this.preference=preference;this.maxBitrateBps=maxBitrateBps;}
        boolean valid(){return quality>=0&&quality<=2&&frameRate>=15&&frameRate<=240&&preference>=0&&preference<=2&&maxBitrateBps>=0&&maxBitrateBps<=100_000_000;}
        JSONObject status(long requestId,boolean accepted){
            try{
                JSONObject vs=new JSONObject().put("quality",quality).put("frame_rate",frameRate).put("preference",preference).put("request_id",requestId).put("accepted",accepted);
                if(maxBitrateBps>0)vs.put("max_bitrate_bps",maxBitrateBps);
                return new JSONObject().put("type",12).put("video_settings",vs);
            }
            catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
        }
    }
    boolean supported,highFrameRate,pending,failed;
    Values selection,applied;
    long requestId,appliedRequestId;
    RemoteVideoSettings(int preference){this(preference,1920);}
    RemoteVideoSettings(int preference,int displayLongEdge){
        this(displayLongEdge>0&&displayLongEdge<=1280?0:1,30,preference,0);
    }
    RemoteVideoSettings(int quality,int frameRate,int preference){
        this(quality,frameRate,preference,0);
    }
    RemoteVideoSettings(int quality,int frameRate,int preference,int maxBitrateBps){
        int q=(quality>=0&&quality<=2)?quality:1;
        int r=(frameRate>=15&&frameRate<=240)?frameRate:30;
        int p=(preference>=0&&preference<=2)?preference:1;
        int b=(maxBitrateBps>=0&&maxBitrateBps<=100_000_000)?maxBitrateBps:0;
        selection=applied=new Values(q,r,p,b);
    }
    void setSupported(boolean value){setSupported(value,false);}
    void setSupported(boolean value,boolean high){supported=value;highFrameRate=value&&high;if(!value){selection=applied;pending=false;failed=false;}}
    long begin(Values value){
        if(!supported||!value.valid()||(!highFrameRate&&value.frameRate>60))return -1;
        requestId=(requestId+1)&0xffffffffL;selection=value;pending=true;failed=false;return requestId;
    }
    void receive(Values value,long responseId,boolean accepted){
        if(!supported||!value.valid()||(!highFrameRate&&value.frameRate>60)||responseId<0||responseId>0xffffffffL||(int)(requestId-responseId)<0)return;
        if(accepted&&(int)(responseId-appliedRequestId)>=0){applied=value;appliedRequestId=responseId;}
        if(responseId!=requestId)return;
        pending=false;failed=!accepted;selection=applied;
    }
    void receive(JSONObject message){
        try{
            if(message.getInt("type")!=12)return;
            JSONObject settings=message.getJSONObject("video_settings");
            for(String key:new String[]{"quality","frame_rate","preference","request_id"}){
                Object value=settings.get(key);if(!(value instanceof Integer)&&!(value instanceof Long))return;
            }
            long quality=settings.getLong("quality"),rate=settings.getLong("frame_rate"),preference=settings.getLong("preference");
            long bitrate=settings.optLong("max_bitrate_bps",0);
            if(quality<0||quality>2||rate<15||rate>240||preference<0||preference>2||bitrate<0||bitrate>100_000_000)return;
            Object accepted=settings.opt("accepted");if(accepted!=null&&!(accepted instanceof Boolean))return;
            receive(new Values((int)quality,(int)rate,(int)preference,(int)bitrate),settings.getLong("request_id"),Boolean.TRUE.equals(accepted));
        }catch(org.json.JSONException ignored){ }
    }
    void expire(long expiredId){if(pending&&expiredId==requestId){selection=applied;pending=false;failed=true;}}
    String feedback(){return !supported?L10n.tr("连接建立后可调整，需被控端支持。"):failed?L10n.tr("调整失败，请重试。"):"";}
}
