import com.gomantv.mandotele.nucleo.*;import java.io.*;import java.nio.file.*;import java.util.*;
public class Prueba{public static void main(String[] a)throws Exception{Map<String,String> m=new HashMap<>();m.put("pin","123456");if(a.length>2){m.put("tele",a[2]);m.put("nombre","TCL");}
Mando x=new Mando(new File(a[0]),()->new String[]{"127.0.0.1"},7466,7467);x.arrancar();
new Servidor(new Servidor.Entorno(){public byte[] archivo(String n)throws IOException{return Files.readAllBytes(Paths.get(a[1],n));}
public synchronized String leer(String k){return m.getOrDefault(k,"");}public synchronized void guardar(String k,String v){m.put(k,v);}
public List<String[]> apps(){return Arrays.asList(new String[]{"com.netflix.ninja","Netflix"},new String[]{"com.google.android.youtube.tv","YouTube"},new String[]{"x.y","App \"rara\" <b>"});}
public byte[] icono(String p){return null;}public String propia(){return "10.0.0.9";}public List<String[]> buscar(){return Arrays.asList(new String[]{"192.168.1.50","TCL C6K Pro"},new String[]{"10.0.0.9","yo"});}},x,8090,"http://127.0.0.1:7480").arrancar();Thread.sleep(999999999);}}
