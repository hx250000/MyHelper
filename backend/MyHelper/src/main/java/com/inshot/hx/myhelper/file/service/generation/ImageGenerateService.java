package com.inshot.hx.myhelper.file.service.generation;

import com.google.genai.Client;
import com.google.genai.errors.ApiException;
import com.google.genai.types.*;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.generation.ImageData;
import com.inshot.hx.myhelper.file.api.dto.generation.ImageGenerateParams;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.imageio.IIOException;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class ImageGenerateService {

    private final @Nullable Client client;
    private final String model;

    private final List<String> supportedSizes = List.of("1K", "2K", "4K");

    public ImageGenerateService(@Nullable Client client, @Value("${AI_IMAGE_MODEL:}") String model) {
        this.client = client;
        this.model = model;
    }

    public void generate(ImageGenerateParams data, List<ImageData> referenceFiles, Path outputPath) throws IOException {
        Path fileName = outputPath == null ? null : outputPath.getFileName();
        if (data == null || !StringUtils.hasText(data.prompt())) {
            log.error("generate 未提供生图提示词 file={} missing={}",
                    fileName, data == null ? "data" : "prompt");
            throw new BusinessException(ResultCode.BAD_REQUEST, "未提供生图提示词");
        }
        if (!StringUtils.hasText(model)) {
            log.error("generate 尚未配置生图模型 file={} setting=AI_IMAGE_MODEL", fileName);
            throw new BusinessException(ResultCode.AI_UNAVAILABLE, "尚未配置生图模型");
        }
        String ratio = StringUtils.hasText(data.aspectRatio()) ? data.aspectRatio().trim() : "1:1";
        var imageConfig = ImageConfig.builder().aspectRatio(ratio);
        if (StringUtils.hasText(data.imageSize())) {
            String size = data.imageSize().strip().toUpperCase(Locale.ROOT);
            if (!supportedSizes.contains(size)) {
                log.error("generate 图片分辨率无效 file={} model={} imageSize={} supportedSizes={}",
                        fileName, model, size, supportedSizes);
                throw new BusinessException(ResultCode.BAD_REQUEST, "图片分辨率无效，仅支持 1K、2K 或 4K");
            }
            imageConfig.imageSize(size);
        }
        var config = GenerateContentConfig.builder()
                .responseModalities("TEXT", "IMAGE")
                .imageConfig(imageConfig)
                .build();

        long startedAt = System.nanoTime();
        List<Part> parts;
        try {
            Content content = buildContent(
                    data.prompt(),
                    referenceFiles
            );
            // 根据content调用模型生图
            var response = requestImage(content, config);
            // 即使模型未返回可保存的图片，也记录本次调用实际报告的用量。
            var usage = response.usageMetadata();
            log.info("生图模型用量 file={} model={} durationMs={} inputTokens={} outputTokens={} thinkingTokens={} totalTokens={}",
                    fileName, model, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt),
                    usage.flatMap(GenerateContentResponseUsageMetadata::promptTokenCount).orElse(null),
                    usage.flatMap(GenerateContentResponseUsageMetadata::candidatesTokenCount).orElse(null),
                    usage.flatMap(GenerateContentResponseUsageMetadata::thoughtsTokenCount).orElse(null),
                    usage.flatMap(GenerateContentResponseUsageMetadata::totalTokenCount).orElse(null));
            parts = response.parts();
        } catch (ApiException | IllegalArgumentException ex) {
            log.error("generate 生图模型调用失败 file={} model={} durationMs={} errorType={} status={} source={}",
                    fileName, model, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt),
                    ex.getClass().getSimpleName(),
                    ex instanceof ApiException api ? api.code() : null, ex.toString());
            throw new BusinessException(ResultCode.AI_UNAVAILABLE, "生图模型调用失败");
        }
        savePng(parts, outputPath);
    }

    // 构建生图content
    private Content buildContent(
            String prompt,
            List<ImageData> referenceImages
    ) {
        List<Part> parts = new ArrayList<>();
        // 添加参考图片
        for (ImageData image : referenceImages) {
            parts.add(Part.fromBytes(
                    image.bytes(),
                    image.mimeType()
            ));
        }
        // 添加生图提示词
        parts.add(Part.fromText(prompt));
        return Content.fromParts(parts.toArray(Part[]::new));
    }

    // 忽略文字和中间推理图片，将最终图片统一保存为 PNG。
    private static void savePng(List<Part> parts, Path outputPath) throws IOException {
        if (parts == null) {
            log.error("savePng 生图模型未返回有效图片 file={} missing=parts", outputPath.getFileName());
            throw new BusinessException(ResultCode.BAD_REQUEST, "生图模型未返回有效图片");
        }
        int imageCount = 0;
        for (Part part : parts) {
            if (part.thought().orElse(false) || part.inlineData().isEmpty()) {
                continue;
            }
            var blob = part.inlineData().get();
            if (!blob.mimeType().orElse("").startsWith("image/") || blob.data().isEmpty()) {
                continue;
            }
            imageCount++;
            BufferedImage image;
            try {
                image = ImageIO.read(new ByteArrayInputStream(blob.data().get()));
            } catch (IIOException ex) {
                log.warn("savePng 跳过无法解码的图片 file={} imageIndex={} errorType={} source={}",
                        outputPath.getFileName(), imageCount, ex.getClass().getSimpleName(), ex.toString());
                continue;
            }
            if (image != null && ImageIO.write(image, "png", outputPath.toFile())) {
                return;
            }
        }
        log.error("savePng 生图模型未返回有效图片 file={} partCount={} imageCount={}",
                outputPath.getFileName(), parts.size(), imageCount);
        throw new BusinessException(ResultCode.BAD_REQUEST, "生图模型未返回有效图片");
    }

    GenerateContentResponse requestImage(
            Content content,
            GenerateContentConfig config
    ) {
        if (client == null) {
            throw new BusinessException(ResultCode.AI_UNAVAILABLE, "尚未配置生图客户端");
        }
        return client.models.generateContent(model, content, config);
    }
}
