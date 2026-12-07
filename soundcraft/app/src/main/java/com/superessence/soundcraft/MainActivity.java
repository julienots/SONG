package com.superessence.soundcraft;
import android.app.Activity;
import android.os.Bundle;
import android.content.Intent;
import android.webkit.*;
import android.net.Uri;
import android.util.Base64;
import android.widget.Toast;
import java.io.OutputStream;
public class MainActivity extends Activity {
 WebView web; byte[] pending; ValueCallback<Uri[]> chooser;
 @Override public void onCreate(Bundle b) {
 super.onCreate(b);
 web=new WebView(this); setContentView(web);
 web.setBackgroundColor(0xff121722);
 WebSettings s=web.getSettings(); s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true); s.setAllowFileAccess(false); s.setAllowContentAccess(true); s.setMediaPlaybackRequiresUserGesture(true);
 web.setWebViewClient(new WebViewClient(){ @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r){ return true; } @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){Uri u=r.getUrl();String path=u.getPath();if(!"https".equals(u.getScheme())||!"soundcraft.local".equals(u.getHost())||path==null||!path.matches("/[a-zA-Z0-9._-]+"))return new WebResourceResponse("text/plain","UTF-8",new java.io.ByteArrayInputStream(new byte[0]));try{String mime=path.endsWith(".js")?"application/javascript":path.endsWith(".css")?"text/css":"text/html";return new WebResourceResponse(mime,"UTF-8",getAssets().open(path.substring(1)));}catch(Exception e){return null;}} });
 web.addJavascriptInterface(new Exporter(),"SoundCraftAndroid");
 web.setWebChromeClient(new WebChromeClient(){ @Override public boolean onShowFileChooser(WebView v,ValueCallback<Uri[]> cb,FileChooserParams p){ if(chooser!=null)chooser.onReceiveValue(null); chooser=cb; try {startActivityForResult(p.createIntent(),12);}catch(Exception e){chooser.onReceiveValue(null);chooser=null;}return true;} });
 web.loadUrl("https://soundcraft.local/index.html");
 }
 class Exporter {
 @JavascriptInterface public void save(String name,String mime,String data){runOnUiThread(()->{
 if(pending!=null){Toast.makeText(MainActivity.this,"Export déjà en cours",Toast.LENGTH_SHORT).show();return;}
 try { if(data.length()>32000000)throw new IllegalArgumentException(); pending=Base64.decode(data,Base64.DEFAULT); Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType(mime.equals("audio/wav")?"audio/wav":"application/json");i.putExtra(Intent.EXTRA_TITLE,name.replaceAll("[^a-zA-Z0-9._ -]","_"));startActivityForResult(i,11); }catch(Exception e){pending=null;Toast.makeText(MainActivity.this,"Export impossible",Toast.LENGTH_LONG).show();}
 });}
 }
 @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);
 if(request==12&&chooser!=null){chooser.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result,data));chooser=null;}
 if(request==11){byte[] bytes=pending;pending=null;if(result!=RESULT_OK||data==null||bytes==null)return;
 new Thread(()->{try(OutputStream out=getContentResolver().openOutputStream(data.getData())){if(out==null)throw new Exception();out.write(bytes);runOnUiThread(()->Toast.makeText(this,"Fichier enregistré",Toast.LENGTH_SHORT).show());}catch(Exception e){runOnUiThread(()->Toast.makeText(this,"Échec de l’enregistrement",Toast.LENGTH_LONG).show());}}).start();}
 }
 @Override protected void onPause(){super.onPause();web.evaluateJavascript("window.stopPlayback?.()",null);}
 @Override protected void onDestroy(){web.destroy();super.onDestroy();}
}