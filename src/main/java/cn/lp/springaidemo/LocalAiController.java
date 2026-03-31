package cn.lp.springaidemo;

import cn.lp.springaidemo.entity.ConversationEntity;
import cn.lp.springaidemo.entity.MessageEntity;
import cn.lp.springaidemo.repository.ConversationRepository;
import cn.lp.springaidemo.repository.MessageRepository;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/ai")
public class LocalAiController {
    private final Map<String, MessageWindowChatMemory> memoryMap = new ConcurrentHashMap<>();
    private final ChatClient chatClient;
    private final MessageRepository messageRepository;
    private final ConversationRepository conversationRepository;
    // 新增成员变量
    private String currentDocumentContent = "";   // 当前上传的文档内容
    private String currentDocumentName = "";

    public LocalAiController(ChatClient.Builder builder, MessageRepository messageRepository, ConversationRepository conversationRepository) {
        this.messageRepository = messageRepository;
        this.conversationRepository = conversationRepository;
        this.chatClient = builder
            .defaultSystem("你是一个聪明、幽默、乐于助人的中文AI助手。回答清晰且专业。")
            .build();
    }

    // 文件上传接口
    @PostMapping("/upload")
    public String uploadFile(@RequestParam("file") MultipartFile file) {
        try {
            if (file.isEmpty()) {
                return "文件为空";
            }
            currentDocumentName = file.getOriginalFilename();
            currentDocumentContent = new String(file.getBytes(), StandardCharsets.UTF_8);

            System.out.println("文件上传成功: " + currentDocumentName + " (" + currentDocumentContent.length() + " 字符)");
            return "文件上传成功：" + currentDocumentName;
        } catch (Exception e) {
            e.printStackTrace();
            return "文件上传失败：" + e.getMessage();
        }
    }

    // 获取当前文档信息（前端显示用）
    @GetMapping("/document-info")
    public Map<String, String> getDocumentInfo() {
        Map<String, String> info = new HashMap<>();
        info.put("name", currentDocumentName);
        info.put("length", String.valueOf(currentDocumentContent.length()));
        return info;
    }

    // ====================== 工具定义 ======================
    @Tool(description = "获取当前系统时间和日期")
    public String getCurrentTime() {
        return "当前时间是：" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm:ss"));
    }

    @Tool(description = "计算器，可以进行加减乘除运算。请直接传入算式，例如：123+456、987*654、1000-234")
    public String calculator(String expression) {
        try {
            expression = expression.replace(" ", "");
            if (expression.contains("+")) {
                String[] parts = expression.split("\\+");
                return String.valueOf(Double.parseDouble(parts[0]) + Double.parseDouble(parts[1]));
            } else if (expression.contains("-")) {
                String[] parts = expression.split("-");
                return String.valueOf(Double.parseDouble(parts[0]) - Double.parseDouble(parts[1]));
            } else if (expression.contains("*")) {
                String[] parts = expression.split("\\*");
                return String.valueOf(Double.parseDouble(parts[0]) * Double.parseDouble(parts[1]));
            } else if (expression.contains("/")) {
                String[] parts = expression.split("/");
                return String.valueOf(Double.parseDouble(parts[0]) / Double.parseDouble(parts[1]));
            }
            return "无法识别的表达式格式";
        } catch (Exception e) {
            return "计算出错，请输入正确的算式";
        }
    }
    // 新增：创建或更新会话
    private void saveOrUpdateConversation(String conversationId, String title) {
        ConversationEntity conv = conversationRepository.findById(conversationId).orElse(new ConversationEntity());
        conv.setId(conversationId);
        conv.setTitle(title);
        conv.setUpdateTime(LocalDateTime.now());
        conversationRepository.save(conv);
    }

    // 在 createNewConversation 相关逻辑中调用（目前前端调用时可手动调用）
    @PostMapping("/save-conversation")
    public void saveConversation(@RequestBody ConversationEntity conv) {
        conversationRepository.save(conv);
    }
    // ====================== 主要接口 ======================

    // ====================== 调整后的 chatStream 方法 ======================
    @GetMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> chatStream(
        @RequestParam String message,
        @RequestParam(defaultValue = "default") String conversationId,
        @RequestParam(required = false) String systemPrompt) {

        String lowerMsg = message.toLowerCase().trim();

        // ====================== 手动拦截 ======================
        if (lowerMsg.contains("几点") || lowerMsg.contains("时间") || lowerMsg.contains("现在")) {
            String timeStr = getCurrentTime();
            return Flux.just(
                ServerSentEvent.<String>builder().data(timeStr).build(),
                ServerSentEvent.<String>builder().data("[DONE]").build()
            );
        }

        if (lowerMsg.contains("计算") || lowerMsg.matches(".*\\d+.*[\\+\\-*/].*\\d+.*")) {
            String result = calculator(message);
            return Flux.just(
                ServerSentEvent.<String>builder().data(result).build(),
                ServerSentEvent.<String>builder().data("[DONE]").build()
            );
        }

        // ====================== 文档上下文处理 ======================
        String documentContext = "";
        if (!currentDocumentContent.isEmpty()) {
            documentContext = "\n\n【当前已上传文档】\n文档名称：" + currentDocumentName +
                "\n文档内容如下：\n" + currentDocumentContent;
        }

        // ====================== 正常调用大模型 ======================
        Map<String, Object> toolContext = new HashMap<>();
        toolContext.put("currentDate", LocalDateTime.now().toLocalDate().toString());

        var promptSpec = chatClient.prompt()
            .advisors(MessageChatMemoryAdvisor.builder(getOrCreateMemory(conversationId)).build())
            .user(message + documentContext)  ; // 关键：把文档内容加入用户消息


        String finalSystem = systemPrompt != null && !systemPrompt.trim().isEmpty()
            ? systemPrompt
            : "你是一个聪明、乐于助人的AI助手。当用户询问时间或计算时，请使用工具。";

        if (!documentContext.isEmpty()) {
            finalSystem += "\n用户上传了文档，请优先基于文档内容回答问题。";
        }

        promptSpec = promptSpec.system(finalSystem);

        return promptSpec.stream()
            .content()
            .map(chunk -> ServerSentEvent.<String>builder().data(chunk).build())
            .concatWith(Mono.just(ServerSentEvent.<String>builder().data("[DONE]").build()))
            .onErrorResume(e -> {
                e.printStackTrace();
                return Mono.just(ServerSentEvent.<String>builder().data("[ERROR] " + e.getMessage()).build());
            });
    }

    @PostMapping("/save-message")
    public void saveMessage(@RequestBody MessageEntity message) {
        System.out.println("保存消息 → conversationId: " + message.getConversationId()
            + ", role: " + message.getRole());
        messageRepository.save(message);

        // 可选：第一条用户消息时更新会话标题
        if ("user".equals(message.getRole())) {
            saveOrUpdateConversation(message.getConversationId(),
                message.getContent().length() > 30
                    ? message.getContent().substring(0, 27) + "..."
                    : message.getContent());
        }
    }

    @GetMapping("/history/{conversationId}")
    public List<MessageEntity> getHistory(@PathVariable String conversationId) {
        return messageRepository.findByConversationIdOrderByCreateTimeAsc(conversationId);
    }

    @PostMapping("/chat/role")
    public String chatWithRole(@RequestBody ChatRoleRequest req) {
        return chatClient.prompt()
            .tools(this)
            .advisors(MessageChatMemoryAdvisor.builder(getOrCreateMemory(req.getConversationId())).build())
            .system(req.getSystemPrompt())
            .user(req.getMessage())
            .call()
            .content();
    }

    @GetMapping("/code")
    public String generateCode(@RequestParam String requirement) {
        String prompt = """
                你是资深 Java Spring Boot 工程师。
                根据用户需求生成完整、可直接运行的代码：
                - 使用 Spring Boot 3.x + Java 17+
                - 代码清晰，包含中文注释
                - 先说明思路，再给出完整代码
                
                需求：%s
                """.formatted(requirement);

        return chatClient.prompt().user(prompt).call().content();
    }
    /**
     * 获取所有会话列表（用于前端加载侧边栏）
     */
    @GetMapping("/conversations")
    public List<ConversationEntity> getAllConversations() {
        return conversationRepository.findAllByOrderByUpdateTimeDesc();
    }
    // ====================== 辅助方法 ======================
    private MessageWindowChatMemory getOrCreateMemory(String conversationId) {
        return memoryMap.computeIfAbsent(conversationId,
            id -> MessageWindowChatMemory.builder().maxMessages(20).build());
    }

    // ====================== Request 类（手动写 get/set） ======================
    public static class ChatRoleRequest {
        private String message;
        private String systemPrompt = "你是一个helpful的AI助手。";
        private String conversationId = "default";

        // Getter 和 Setter
        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }

        public String getSystemPrompt() {
            return systemPrompt;
        }

        public void setSystemPrompt(String systemPrompt) {
            this.systemPrompt = systemPrompt;
        }

        public String getConversationId() {
            return conversationId;
        }

        public void setConversationId(String conversationId) {
            this.conversationId = conversationId;
        }
    }
}