package android.webkit;

import java.io.InputStream;
import java.util.Map;

/** Android resource replacement response. */
public class WebResourceResponse {
    private String mimeType;
    private String encoding;
    private int statusCode=200;
    private String reasonPhrase="OK";
    private Map<String,String> responseHeaders;
    private InputStream data;

    public WebResourceResponse(String mimeType,String encoding,InputStream data) {
        setMimeType(mimeType);setEncoding(encoding);setData(data);
    }
    public WebResourceResponse(String mimeType,String encoding,int statusCode,String reasonPhrase,
                               Map<String,String> responseHeaders,InputStream data) {
        this(mimeType,encoding,data);
        setStatusCodeAndReasonPhrase(statusCode,reasonPhrase);
        setResponseHeaders(responseHeaders);
    }
    public String getMimeType(){return mimeType;}
    public void setMimeType(String value){mimeType=value;}
    public String getEncoding(){return encoding;}
    public void setEncoding(String value){encoding=value;}
    public int getStatusCode(){return statusCode;}
    public String getReasonPhrase(){return reasonPhrase;}
    public void setStatusCodeAndReasonPhrase(int code,String reason){
        if(code<100||code>599||(code>=300&&code<=399))throw new IllegalArgumentException("Unsupported response status");
        if(reason==null||reason.trim().isEmpty()||reason.chars().anyMatch(c->c<32||c>126))
            throw new IllegalArgumentException("Invalid reason phrase");
        statusCode=code;reasonPhrase=reason;
    }
    public Map<String,String> getResponseHeaders(){return responseHeaders;}
    public void setResponseHeaders(Map<String,String> headers){responseHeaders=headers;}
    public InputStream getData(){return data;}
    public void setData(InputStream value){data=value;}
}
