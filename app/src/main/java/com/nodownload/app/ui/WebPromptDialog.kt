package com.nodownload.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nodownload.app.browser.WebContextMenuRequest
import com.nodownload.app.browser.WebPromptRequest
import com.nodownload.app.ui.theme.ObsidianColors
import org.mozilla.geckoview.GeckoSession

@Composable
fun WebPromptDialog(
    request: WebPromptRequest,
    onResolved: () -> Unit
) {
    Dialog(
        onDismissRequest = {
            request.dismiss()
            onResolved()
        }
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = ObsidianColors.SheetSurface,
            border = BorderStroke(1.dp, ObsidianColors.BorderBright),
            shadowElevation = 20.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (request) {
                    is WebPromptRequest.Alert -> {
                        Text(
                            text = request.prompt.title?.takeIf { it.isNotBlank() } ?: "网页提示",
                            color = ObsidianColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = request.prompt.message.orEmpty(),
                            color = ObsidianColors.TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(ObsidianColors.PrimaryGradient)
                                .clickable {
                                    request.dismiss()
                                    onResolved()
                                }
                                .padding(vertical = 11.dp)
                        ) {
                            Text("知道了", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    is WebPromptRequest.Confirm -> {
                        Text(
                            text = request.prompt.title?.takeIf { it.isNotBlank() } ?: "网页确认",
                            color = ObsidianColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = request.prompt.message.orEmpty(),
                            color = ObsidianColors.TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(ObsidianColors.InteractiveSurface)
                                    .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(12.dp))
                                    .clickable {
                                        request.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE)
                                        onResolved()
                                    }
                                    .padding(vertical = 11.dp)
                            ) {
                                Text("取消", color = ObsidianColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(ObsidianColors.PrimaryGradient)
                                    .clickable {
                                        request.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE)
                                        onResolved()
                                    }
                                    .padding(vertical = 11.dp)
                            ) {
                                Text("确定", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    is WebPromptRequest.TextInput -> {
                        var value by remember(request) { mutableStateOf(request.prompt.defaultValue.orEmpty()) }
                        Text(
                            text = request.prompt.title?.takeIf { it.isNotBlank() } ?: "网页输入",
                            color = ObsidianColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (!request.prompt.message.isNullOrBlank()) {
                            Text(
                                text = request.prompt.message.orEmpty(),
                                color = ObsidianColors.TextSecondary,
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(ObsidianColors.Canvas)
                                .border(1.dp, ObsidianColors.BorderBright, RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            BasicTextField(
                                value = value,
                                onValueChange = { value = it },
                                singleLine = true,
                                textStyle = TextStyle(color = ObsidianColors.TextPrimary, fontSize = 14.sp),
                                cursorBrush = SolidColor(ObsidianColors.Cyan),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(ObsidianColors.InteractiveSurface)
                                    .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(12.dp))
                                    .clickable {
                                        request.dismiss()
                                        onResolved()
                                    }
                                    .padding(vertical = 11.dp)
                            ) {
                                Text("取消", color = ObsidianColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(ObsidianColors.PrimaryGradient)
                                    .clickable {
                                        request.confirm(value)
                                        onResolved()
                                    }
                                    .padding(vertical = 11.dp)
                            ) {
                                Text("确定", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    is WebPromptRequest.Choice -> {
                        val isMultiple = request.prompt.type == GeckoSession.PromptDelegate.ChoicePrompt.Type.MULTIPLE
                        val flatChoices = remember(request) {
                            flattenChoices(request.prompt.choices)
                        }
                        val selectedIds = remember(request) {
                            mutableStateListOf<String>().apply {
                                flatChoices.filter { it.selected }.forEach { add(it.id) }
                            }
                        }

                        Text(
                            text = request.prompt.title?.takeIf { it.isNotBlank() }
                                ?: request.prompt.message?.takeIf { it.isNotBlank() }
                                ?: "请选择",
                            color = ObsidianColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )

                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            flatChoices.forEach { choice ->
                                if (choice.separator) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(1.dp)
                                            .background(ObsidianColors.BorderHairline)
                                    )
                                } else {
                                    val isSel = choice.id in selectedIds
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(
                                                if (isSel) ObsidianColors.Cyan.copy(alpha = 0.16f)
                                                else ObsidianColors.ElevatedCard
                                            )
                                            .border(
                                                1.dp,
                                                if (isSel) ObsidianColors.Cyan.copy(alpha = 0.45f)
                                                else ObsidianColors.BorderHairline,
                                                RoundedCornerShape(12.dp)
                                            )
                                            .clickable(enabled = !choice.disabled) {
                                                if (isMultiple) {
                                                    val cid = choice.id
                                                    if (cid in selectedIds) selectedIds.remove(cid) else selectedIds.add(cid)
                                                } else {
                                                    request.confirmSingle(choice)
                                                    onResolved()
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp)
                                    ) {
                                        Text(
                                            text = choice.label.orEmpty(),
                                            color = when {
                                                choice.disabled -> ObsidianColors.TextMuted
                                                isSel -> ObsidianColors.Cyan
                                                else -> ObsidianColors.TextPrimary
                                            },
                                            fontSize = 13.sp,
                                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (isSel) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = ObsidianColors.Cyan,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (isMultiple) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(ObsidianColors.InteractiveSurface)
                                        .clickable {
                                            request.dismiss()
                                            onResolved()
                                        }
                                        .padding(vertical = 10.dp)
                                ) {
                                    Text("取消", color = ObsidianColors.TextPrimary, fontSize = 13.sp)
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(ObsidianColors.PrimaryGradient)
                                        .clickable {
                                            request.confirmMultiple(selectedIds.toTypedArray())
                                            onResolved()
                                        }
                                        .padding(vertical = 10.dp)
                                ) {
                                    Text("确定", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun WebContextMenuDialog(
    request: WebContextMenuRequest,
    onOpenInNewTab: (url: String, isPrivate: Boolean) -> Unit,
    onCopyLink: (url: String) -> Unit,
    onDismiss: () -> Unit
) {
    val targetUrl = request.targetUrl
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = ObsidianColors.SheetSurface,
            border = BorderStroke(1.dp, ObsidianColors.BorderBright),
            shadowElevation = 20.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = request.displayTitle,
                    color = ObsidianColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = targetUrl,
                    color = ObsidianColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))

                ContextActionRow(
                    icon = Icons.AutoMirrored.Rounded.OpenInNew,
                    label = "在新标签页打开",
                    tint = ObsidianColors.Cyan,
                    onClick = {
                        onOpenInNewTab(targetUrl, false)
                        onDismiss()
                    }
                )
                ContextActionRow(
                    icon = Icons.Rounded.VisibilityOff,
                    label = "在无痕标签页打开",
                    tint = Color(0xFFC084FC),
                    onClick = {
                        onOpenInNewTab(targetUrl, true)
                        onDismiss()
                    }
                )
                ContextActionRow(
                    icon = Icons.Rounded.ContentCopy,
                    label = "复制链接地址",
                    tint = ObsidianColors.Emerald,
                    onClick = {
                        onCopyLink(targetUrl)
                        onDismiss()
                    }
                )
            }
        }
    }
}

@Composable
private fun ContextActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ObsidianColors.ElevatedCard)
            .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, color = ObsidianColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

private fun flattenChoices(
    choices: Array<GeckoSession.PromptDelegate.ChoicePrompt.Choice>?
): List<GeckoSession.PromptDelegate.ChoicePrompt.Choice> {
    if (choices == null) return emptyList()
    val out = mutableListOf<GeckoSession.PromptDelegate.ChoicePrompt.Choice>()
    for (c in choices) {
        if (!c.items.isNullOrEmpty()) {
            out.addAll(flattenChoices(c.items))
        } else {
            out.add(c)
        }
    }
    return out
}
