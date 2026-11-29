package com.truehdrdemo;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;

import java.nio.ByteBuffer;

/** GPU supersample + sub-frame accumulation of the RGBA16F linear Rec.2020 scene, then ST.2084 PQ16 packing. */
final class Grabber {
    private static int accProg, packProg, accTex, ssbo;
    private static ByteBuffer cpu;
    private static final int W = Director.OUT_W, H = Director.OUT_H, BYTES = W * H * 6;

    private static final String PQ = """
            vec3 toPQ(vec3 n){ vec3 p=pow(clamp(n/10000.0,0.0,1.0),vec3(0.1593017578125));
              return pow((0.8359375+18.8515625*p)/(1.0+18.6875*p),vec3(78.84375)); }
            vec3 fromPQ(vec3 e){ vec3 p=pow(e,vec3(1.0/78.84375));
              return pow(max(p-0.8359375,0.0)/(18.8515625-18.6875*p),vec3(1.0/0.1593017578125))*10000.0; }
            """;
    private static final String ACC = "#version 430\nlayout(local_size_x=8,local_size_y=8) in;\n" + PQ + """
            uniform sampler2D src; uniform int ss; uniform float w; uniform int first;
            layout(rgba32f,binding=0) uniform image2D acc;
            void main(){ ivec2 o=ivec2(gl_GlobalInvocationID.xy); vec3 s=vec3(0);
              for(int y=0;y<ss;y++) for(int x=0;x<ss;x++){
                vec3 c=texelFetch(src,o*ss+ivec2(x,y),0).rgb;
                if(any(isnan(c))||any(isinf(c))) c=vec3(0);
                s+=toPQ(clamp(c*100.0,0.0,1000.0)); }
              vec3 lin=fromPQ(s/float(ss*ss))*w;
              if(first==0) lin+=imageLoad(acc,o).rgb;
              imageStore(acc,o,vec4(lin,1)); }
            """;
    private static final String PACK = "#version 430\nlayout(local_size_x=8,local_size_y=8) in;\n" + PQ + """
            layout(rgba32f,binding=0) uniform readonly image2D acc; uniform ivec2 sz;
            layout(std430,binding=7) writeonly buffer O{ uint d[]; };
            void main(){ ivec2 g=ivec2(gl_GlobalInvocationID.xy); if(g.x*2>=sz.x||g.y>=sz.y) return;
              int sy=sz.y-1-g.y;
              uvec3 a=uvec3(toPQ(imageLoad(acc,ivec2(g.x*2,sy)).rgb)*65535.0+0.5);
              uvec3 b=uvec3(toPQ(imageLoad(acc,ivec2(g.x*2+1,sy)).rgb)*65535.0+0.5);
              int i=(g.y*(sz.x/2)+g.x)*3;
              d[i]=a.r|(a.g<<16); d[i+1]=a.b|(b.r<<16); d[i+2]=b.g|(b.b<<16); }
            """;

    private static int prog(String src) {
        int s = GL20.glCreateShader(GL43.GL_COMPUTE_SHADER);
        GL20.glShaderSource(s, src);
        GL20.glCompileShader(s);
        if (GL20.glGetShaderi(s, GL20.GL_COMPILE_STATUS) == 0) throw new RuntimeException(GL20.glGetShaderInfoLog(s));
        int p = GL20.glCreateProgram();
        GL20.glAttachShader(p, s);
        GL20.glLinkProgram(p);
        GL20.glDeleteShader(s);
        if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == 0) throw new RuntimeException(GL20.glGetProgramInfoLog(p));
        return p;
    }

    private static void ensure() {
        if (accProg != 0) return;
        accProg = prog(ACC);
        packProg = prog(PACK);
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        accTex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, accTex);
        GL42.glTexStorage2D(GL11.GL_TEXTURE_2D, 1, GL30.GL_RGBA32F, W, H);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        ssbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, ssbo);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, BYTES, GL15.GL_STREAM_READ);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        cpu = BufferUtils.createByteBuffer(BYTES);
    }

    static void accumulate(int tex, int ss, float w, boolean first) {
        int prevProg = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevAct = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        ensure();
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevSamp = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
        GL33.glBindSampler(0, 0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL20.glUseProgram(accProg);
        GL20.glUniform1i(GL20.glGetUniformLocation(accProg, "src"), 0);
        GL20.glUniform1i(GL20.glGetUniformLocation(accProg, "ss"), ss);
        GL20.glUniform1f(GL20.glGetUniformLocation(accProg, "w"), w);
        GL20.glUniform1i(GL20.glGetUniformLocation(accProg, "first"), first ? 1 : 0);
        GL42.glBindImageTexture(0, accTex, 0, false, 0, GL15.GL_READ_WRITE, GL30.GL_RGBA32F);
        GL42.glMemoryBarrier(GL42.GL_ALL_BARRIER_BITS);
        GL43.glDispatchCompute((W + 7) / 8, (H + 7) / 8, 1);
        GL42.glMemoryBarrier(GL42.GL_ALL_BARRIER_BITS);
        GL42.glBindImageTexture(0, 0, 0, false, 0, GL15.GL_READ_WRITE, GL30.GL_RGBA32F);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        GL33.glBindSampler(0, prevSamp);
        GL13.glActiveTexture(prevAct);
        GL20.glUseProgram(prevProg);
    }

    static byte[] readPq48() {
        int prevProg = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        GL20.glUseProgram(packProg);
        GL20.glUniform2i(GL20.glGetUniformLocation(packProg, "sz"), W, H);
        GL42.glBindImageTexture(0, accTex, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_RGBA32F);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 7, ssbo);
        GL43.glDispatchCompute((W / 2 + 7) / 8, (H + 7) / 8, 1);
        GL42.glMemoryBarrier(GL42.GL_ALL_BARRIER_BITS);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, ssbo);
        cpu.clear();
        GL15.glGetBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0, cpu);
        byte[] out = new byte[BYTES];
        cpu.get(out);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 7, 0);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        GL42.glBindImageTexture(0, 0, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_RGBA32F);
        GL20.glUseProgram(prevProg);
        return out;
    }
}
