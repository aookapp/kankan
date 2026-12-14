package app.kankantv.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
internal fun IconArt(icon: LauncherIcon, modifier: Modifier) {
    val shape=RoundedCornerShape(24)
    Image(painterResource(icon.artwork),null,modifier.clip(shape).background(Color(icon.paper))
        .border(1.dp, Color.White.copy(alpha=.14f), shape))
}

@Composable
internal fun IconPicker(session: PanelSession,route: Route,revision: Int) {
    val selected=LauncherIcon.current(session.a)
    val defaultIcon=LauncherIcon.defaultFor(session.a)
    val initial=remember(route){selected}
    val easy=session.simple
    val fontScale=LocalDensity.current.fontScale
    val active=session.current===route
    fun use(icon: LauncherIcon){
        if(session.current !== route || icon==LauncherIcon.current(session.a))return
        if(LauncherIcon.select(session.a,icon))session.a.render()
        else session.a.toast("切换未完成，请检查桌面设置")
    }
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val columns=if(maxWidth<270.dp||fontScale>1.25f||easy&&maxWidth<340.dp) 2 else 3
        val size=if(maxWidth>=360.dp||columns==2)76.dp else 62.dp
        Column(Modifier.fillMaxWidth().panelScroll(route.scroll),verticalArrangement=Arrangement.spacedBy(6.dp)){
            for(row in LauncherIcon.values().toList().chunked(columns)){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    for(icon in row){
                        val chosen=icon==selected
                        SurfaceButton(onClick={use(icon)},modifier=Modifier.weight(1f),
                            caption=icon.label+(if(chosen)"，当前图标" else ""),
                            autoFocus=active&&session.tv&&icon==initial,active=chosen,
                            onFocus={route.focus=icon.label}){ fg,_ ->
                            Column(Modifier.fillMaxWidth().padding(vertical=10.dp),
                                horizontalAlignment=Alignment.CenterHorizontally){
                                Box(contentAlignment=Alignment.BottomEnd){
                                    IconArt(icon,Modifier.size(size))
                                    if(chosen) Box(Modifier.size(24.dp).background(Color(PlayerStyle.ON),CircleShape)
                                        .border(2.dp,Pearl,CircleShape),contentAlignment=Alignment.Center){
                                        Glyph(R.drawable.ic_check,Pearl,15)
                                    }
                                }
                                Spacer(Modifier.height(7.dp))
                                OneLine(icon.label,fg,if(easy)18 else 15,chosen)
                            }
                        }
                    }
                    repeat(columns-row.size) {Spacer(Modifier.weight(1f))}
                }
            }
            DividerLine()
            PanelRow("恢复默认图标",R.drawable.ic_refresh_cw,chevron=false,
                disabled=selected==defaultIcon,onFocus={route.focus="恢复默认图标"}){use(defaultIcon)}
            Detail(if(session.tv)"电视桌面可能稍后更新，部分机型使用固定横幅。"
                else "桌面图标可能稍后更新。开启系统主题图标时，颜色由系统决定。")
        }
    }
}
