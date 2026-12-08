package com.sjdddd.sojsandbox.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * @Author: 沈佳栋
 * @Description: TODO
 * @DateTime: 2024/3/6 21:56
 **/
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExecuteCodeRequest {

    // 一组输入
    private List<String> inputList;

    private String code;

    private String language;

    /** Per-case time limit (ms). */
    private Long timeLimit;

    /** Memory limit (KB). */
    private Long memoryLimit;
    
    // 用户ID（用于安全检查和速率限制）
    private String userId;
    
    // 题目ID（可选，用于日志记录）
    private Long questionId;
    
    // 提交ID（可选，用于关联提交记录）
    private Long submitId;

}
