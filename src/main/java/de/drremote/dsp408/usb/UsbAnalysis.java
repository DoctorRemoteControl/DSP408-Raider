package de.drremote.dsp408.usb;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.drremote.dsp408.capture.CaptureMeterReport;
import de.drremote.dsp408.decode.DspLibLookup;
import de.drremote.dsp408.decode.WriteDecodeService;
import de.drremote.dsp408.model.ProxyResponse;
import de.drremote.dsp408.model.SniffedFrame;
import de.drremote.dsp408.protocol.DspFrameDecoder;
import de.drremote.dsp408.snapshot.SnapshotFrames;
import java.io.IOException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Passive framing recognition. Raw USB evidence is retained even when framing is unknown. */
public final class UsbAnalysis {
    private static final ObjectMapper JSON=new ObjectMapper();
    private UsbAnalysis(){ }
    public static String decode(Path input,int bus,int device,Path library)throws IOException {
        if(bus<1||bus>65535||device<1||device>127)throw new IllegalArgumentException("Select a valid USB bus and device address");
        if(!Files.isRegularFile(input))throw new IOException("USB capture must be a regular file");
        byte[] bytes;try(var stream=Files.newInputStream(input)){bytes=stream.readNBytes(64*1024*1024+1);}
        if(bytes.length>64*1024*1024)throw new IOException("USB capture exceeds 64 MiB");
        String hash;try{hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        UsbCapture capture=UsbCaptureReader.read(bytes);
        WriteDecodeService fieldDecoder=null;
        if(library!=null){
            if(!Files.isRegularFile(library))throw new IOException("Field library must be a regular file");
            byte[] content;try(var stream=Files.newInputStream(library)){content=stream.readNBytes(4*1024*1024+1);}
            if(content.length>4*1024*1024)throw new IOException("Field library exceeds 4 MiB");
            fieldDecoder=new WriteDecodeService(DspLibLookup.load(content));
        }
        StringBuilder raw=new StringBuilder();Map<Integer,DspFrameDecoder> decoders=new HashMap<>();
        StringBuilder interpretations=new StringBuilder();int recognized=0;
        long badChecksums=0;int selected=0,truncated=0;
        boolean continuity=capture.warnings().isEmpty();Path sidecar=input.resolveSibling(input.getFileName()+".json");
        if(Files.isRegularFile(sidecar)){
            try(var stream=Files.newInputStream(sidecar)){
                byte[] meta=stream.readNBytes(65537);if(meta.length>65536)throw new IOException("USB metadata exceeds 64 KiB");
                var metadata=JSON.readTree(meta);if(metadata==null||!metadata.isObject())throw new IOException("Invalid USB capture metadata");
                continuity=continuity&&metadata.path("complete").asBoolean(false)&&metadata.path("dropped").asLong(0)==0;
            }
        }
        var miniContext = CaptureMeterReport.forUsb();
        for(UsbTransfer transfer:capture.transfers()){
            if(transfer.bus()!=bus||transfer.device()!=device)continue;
            selected++;byte[] data=transfer.data();
            raw.append("event ").append(selected).append(" time-us=").append(transfer.timestampMicros()).append(transfer.inbound()?" IN":" OUT")
                    .append(" endpoint=0x").append(String.format("%02x",transfer.endpoint())).append(" ").append(transfer.phase())
                    .append(" status=").append(transfer.status()).append(transfer.truncated()?" TRUNCATED":"").append("\n  raw: ").append(HexFormat.of().formatHex(data)).append('\n');
            if(raw.length()>16*1024*1024)throw new IOException("USB report exceeds 16 MiB; use a shorter or more specific capture");
            int key=transfer.endpoint();
            if(transfer.truncated()||transfer.phase().equals("ERROR")||(transfer.phase().equals("COMPLETE")&&transfer.status()!=0)){
                if(transfer.truncated())truncated++;
                decoders.remove(key);
                miniContext.clearContext();
                continue;
            }
            if((key&0x0f)==0||data.length==0||!(transfer.inbound()?transfer.phase().equals("COMPLETE"):transfer.phase().equals("SUBMIT")))continue;
            if(!continuity)decoders.remove(key);
            var parser=decoders.computeIfAbsent(key,ignored->new DspFrameDecoder());
            // A malformed frame can defer recognition of several earlier frames.
            boolean wholeTransfer = parser.pendingBytes() == 0;
            if (!wholeTransfer) miniContext.clearContext();
            for(var frame:parser.accept(data)){
                if(!frame.checksumValid()){
                    badChecksums++;
                    miniContext.clearContext();
                    continue;
                }
                var checked=SnapshotFrames.checked(new ProxyResponse(frame.raw(),frame.payload(),true),null,null);
                recognized++;String direction=transfer.inbound()?"DSP_TO_PC":"PC_TO_DSP";
                interpretations.append(direction).append(' ').append(checked.commandHex()).append(' ').append(checked.payloadAscii()).append("\n  payload: ").append(checked.payloadHex()).append('\n');
                byte[] payload = checked.payload();
                miniContext.observe(transfer.inbound(), payload, continuity && wholeTransfer, interpretations);
                if(fieldDecoder!=null&&!transfer.inbound()&&!miniContext.suppressLibraryPresetRequest(payload))interpretations.append(fieldDecoder.decode(new SniffedFrame(direction,frame.raw(),payload,checked.command(),checked.payloadLen(),true)).format()).append('\n');
                if(raw.length()+interpretations.length()>16*1024*1024)throw new IOException("USB report exceeds 16 MiB; use a shorter capture");
            }
        }
        StringBuilder report=new StringBuilder("USB capture analysis\nsource SHA256: ").append(hash).append("\nformat: ").append(capture.format())
                .append("\ntarget: bus ").append(bus).append(" device ").append(device).append("\nselected USB events: ").append(selected)
                .append("\nrecognized DSP frames: ").append(recognized).append("\nchecksum-invalid: ").append(badChecksums).append("\ntruncated transfers: ").append(truncated)
                .append("\nExisting framing recognition only; USB protocol compatibility is not established.\nOUT submissions describe requests, not confirmed DSP changes.\n");
        for(String warning:capture.warnings())report.append("warning: ").append(warning).append('\n');
        if(!continuity)report.append("warning: capture continuity is unverified. USB analysis keeps cross-transfer reassembly disabled and skips Mini context.\n");
        report.append('\n').append(raw).append("\nDSP capture: ").append(recognized).append(" frames\n").append(interpretations);
        if(report.length()>16*1024*1024||report.toString().getBytes(StandardCharsets.UTF_8).length>16*1024*1024)throw new IOException("USB report exceeds 16 MiB; use a shorter capture");
        return report.toString();
    }
}
