// IModelImporter.aidl
package com.aibox.plugin;

import android.os.ParcelFileDescriptor;

/**
 * 可选模型导入器接口。
 *
 * 宿主负责文件访问、staging、最终存储和 ModelRegistry；
 * 插件只做格式识别、角色映射、兼容性判断。
 * 所有内容走 fd + JSON，避免插件拿到任意路径。
 */
interface IModelImporter {
    boolean canHandle(in String fileName, in String mimeType, in String configJson);

    /** 返回 ImportPlan JSON：components / runtime / warnings / estimatedRamMb。 */
    String inspect(in ParcelFileDescriptor fd, in String fileName, in String configJson);

    /** 返回 ImportResult JSON：modelId / files / warnings。 */
    String importModel(in ParcelFileDescriptor fd, in String planJson, in String destDir);

    /** 返回 ValidationResult JSON。 */
    String validate(in String modelId);

    void cleanup(in String modelId);
}
