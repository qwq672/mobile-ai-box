package com.aibox.ui.models

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import com.aibox.domain.cloud.WebSearchDialects

/** 供应商联网参数方言紧凑下拉选择器（编辑页 / 添加页 / 聊天联网面板共用）。 */
@Composable
fun WebSearchDialectSelector(
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier = modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { open = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                "参数方言：" + WebSearchDialects.label(selected),
                fontFamily = FontFamily.SansSerif,
                fontSize = MaterialTheme.typography.labelLarge.fontSize,
                modifier = Modifier.weight(1f),
                maxLines = 1
            )
            Icon(Icons.Outlined.ExpandMore, contentDescription = "选择方言")
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.fillMaxWidth(0.92f)
        ) {
            WebSearchDialects.options.forEach { (id, label) ->
                DropdownMenuItem(
                    text = { Text(label, fontFamily = FontFamily.SansSerif) },
                    onClick = {
                        open = false
                        onSelect(id)
                    }
                )
            }
        }
    }
}
