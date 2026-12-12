import it.musicmatch.mobile.LoudMeter;
public class LoudTest {
  static int fails=0;
  static void check(String n, boolean ok, String v){System.out.println((ok?"ok   ":"FAIL ")+n+" "+v);if(!ok)fails++;}
  static LoudMeter.Stats sine(int fs,double hz,double[] dbs,double secEach,double phase){
    LoudMeter m=new LoudMeter(fs,2);float[] b=new float[2*1024];long t=0;
    for(double db:dbs){double a=Math.pow(10,db/20);long n=(long)(secEach*fs);for(long i=0;i<n;){int k=(int)Math.min(1024,n-i);for(int j=0;j<k;j++){float v=(float)(a*Math.sin(2*Math.PI*hz*(t+j)/fs+phase));b[2*j]=v;b[2*j+1]=v;}m.push(b,k);i+=k;t+=k;}}
    return m.finish(400);}
  public static void main(String[] a){
    for(int fs:new int[]{44100,48000}){LoudMeter.Stats s=sine(fs,1000,new double[]{-23},20,0);check("1kHz -23 dBFS @"+fs,Math.abs(s.integrated+23)<0.1,String.format("%.2f LUFS",s.integrated));}
    LoudMeter.Stats s=sine(48000,1000,new double[]{-20,-30},20,0);check("LRA 10 LU (EBU 3342 #1)",Math.abs(s.lra-10)<1,String.format("%.2f LU",s.lra));
    s=sine(48000,1000,new double[]{-20,-30,-20},20,0);check("Integrato gate relativo",Math.abs(s.integrated-(-21.7))<0.6,String.format("%.2f",s.integrated));
    s=sine(48000,12000,new double[]{0},2,Math.PI/4);check("Picco reale 12 kHz fase 45°",Math.abs(s.truePeak)<0.4&&s.samplePeak<-2.5,String.format("TP %.2f dBTP, SP %.2f dBFS",s.truePeak,s.samplePeak));
    s=sine(48000,1000,new double[]{-100},5,0);check("Silenzio",s.silent(),String.format("%.1f",s.integrated));
    // limitatore
    int fs=48000,ch=2,n=fs*5;java.util.Random r=new java.util.Random(1);float[] x=new float[n*ch],y=new float[(n+2000)*ch];
    for(int i=0;i<n;i++){float v=(float)(Math.sin(i*2*Math.PI*220/fs)*0.5*(i%48000<300?3.5:1)+r.nextGaussian()*0.05);x[2*i]=v;x[2*i+1]=-v;}
    LoudMeter.Limiter L=new LoudMeter.Limiter(fs,ch,0.84f,5,80);int w=0;float[] tmp=new float[1024*ch];
    for(int i=0;i<n;i+=1024){int k=Math.min(1024,n-i);System.arraycopy(x,i*ch,tmp,0,k*ch);float[] out=new float[k*ch];int m=L.process(tmp,k,out);System.arraycopy(out,0,y,w*ch,m*ch);w+=m;}
    float[] out=new float[L.latency()*ch+ch];int m=L.flush(out);System.arraycopy(out,0,y,w*ch,m*ch);w+=m;
    float mx=0;for(int i=0;i<w*ch;i++)mx=Math.max(mx,Math.abs(y[i]));
    check("Limitatore: lunghezza",w==n,w+" / "+n);check("Limitatore: tetto",mx<=0.8401f,""+mx);
    double err=0;int cnt=0;int lat=0;for(int i=0;i<n;i++){if(Math.abs(x[2*i])<0.6){err+=Math.abs(y[2*i]-x[2*i]);cnt++;}}
    check("Limitatore: trasparente sotto soglia",err/cnt<0.05,String.format("%.4f",err/cnt));
    for(double hz:new double[]{1000,12000}){LoudMeter.Shelf sh=new LoudMeter.Shelf(48000,1,8000,2);float[] z=new float[48000];for(int i=0;i<z.length;i++)z[i]=(float)Math.sin(2*Math.PI*hz*i/48000)*.5f;sh.process(z,z.length);float pk=0;for(int i=24000;i<z.length;i++)pk=Math.max(pk,Math.abs(z[i]));double db=20*Math.log10(pk/.5);check("Esaltatore "+(int)hz+" Hz",hz<5000?Math.abs(db)<0.3:Math.abs(db-2)<0.4,String.format("%+.2f dB",db));}
    // album: due brani separati = un unico programma concatenato
    LoudMeter.Stats t1=sine(48000,1000,new double[]{-20},20,0), t2=sine(48000,1000,new double[]{-30},20,0), cat=sine(48000,1000,new double[]{-20,-30},20,0);
    double alb=LoudMeter.integrated(java.util.Arrays.asList(t1.blocks,t2.blocks));
    check("Album con gate globale",Math.abs(alb-cat.integrated)<0.1,String.format("%.2f vs %.2f LUFS",alb,cat.integrated));
    try{java.io.ByteArrayOutputStream bo=new java.io.ByteArrayOutputStream();t1.write(new java.io.DataOutputStream(bo));
      LoudMeter.Stats rd=LoudMeter.Stats.read(new java.io.DataInputStream(new java.io.ByteArrayInputStream(bo.toByteArray())));
      check("Cache misura",rd.integrated==t1.integrated&&rd.truePeak==t1.truePeak&&rd.blocks.length==t1.blocks.length&&rd.envelope.length==t1.envelope.length,rd.blocks.length+" blocchi, "+bo.size()+" byte");
    }catch(Exception e){check("Cache misura",false,e.toString());}
    long t0=System.nanoTime();LoudMeter mm=new LoudMeter(44100,2);float[] big=new float[44100*2];for(int k=0;k<240;k++)mm.push(big,44100);mm.finish(400);
    System.out.printf("Velocità: 4 min stereo misurati in %.2f s%n",(System.nanoTime()-t0)/1e9);
    if(fails>0)System.exit(1);
  }
}
