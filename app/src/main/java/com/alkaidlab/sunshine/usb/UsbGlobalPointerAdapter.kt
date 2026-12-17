package com.alkaidlab.sunshine.usb

import com.alkaidlab.sunshine.i18n.tr

import android.content.*
import android.hardware.display.DisplayManager
import android.os.*
import android.view.Display
import com.alkaidlab.sunshine.service.IUsbPointerService
import com.alkaidlab.sunshine.service.PrivilegedShell
import com.alkaidlab.sunshine.service.ShizukuServiceBootstrap
import com.alkaidlab.sunshine.service.UsbDapProbe
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import rikka.shizuku.Shizuku

/** Independent from capture and controller settings. Enabled only with the USB master switch. */
object UsbGlobalPointerAdapter {
    private val thread=HandlerThread("Sunshine-USB-Global").apply { start() }
    private val handler=Handler(thread.looper)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val owner=Binder()
    private var app: Context?=null
    private var wanted=false
    private var binding=false
    private var preparing=false
    private var bindAt=0L
    private var epoch=0
    private var remote: IUsbPointerService?=null
    private var args: Shizuku.UserServiceArgs?=null
    private var connection: ServiceConnection?=null
    val status=MutableStateFlow(tr("USB 全局触控板关闭", "Global USB touchpad off"))
    fun start(context: Context) { handler.post {
        app=context.applicationContext
        wanted=enabled()
        if(wanted){handler.removeCallbacks(tick);handler.post(tick)}
    } }
    fun changed(context: Context) { handler.post {
        app=context.applicationContext;wanted=enabled()
        handler.removeCallbacks(tick)
        if(wanted) handler.post(tick) else {disconnect();status.value=tr("USB 全局触控板关闭", "Global USB touchpad off")}
    } }
    fun stop() {handler.post{wanted=false;handler.removeCallbacks(tick);disconnect();status.value=tr("USB 全局触控板关闭", "Global USB touchpad off")}}
    private fun enabled()=UsbManagementConsent.isEnabled(app)
    private fun identities():IntArray = app?.let {UsbDapProbe.manager(it)?.deviceList?.values?.map { d ->
        ((d.vendorId and 0xffff) shl 16) or (d.productId and 0xffff)
    }?.distinct()?.toIntArray()} ?: intArrayOf()
    private fun rotation():Int = app?.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
    private val tick=object:Runnable {
        override fun run(){
            if(!wanted||!enabled()){disconnect();return}
            if(binding&&SystemClock.uptimeMillis()-bindAt>10000){disconnect()}
            val svc=remote
            if(svc!=null) try {
                svc.configure(identities(),rotation())
                val info=svc.status();status.value=tr("USB 全局触控板：", "Global USB touchpad: ")+info
            } catch(_:Exception){disconnect()}
            else connect()
            if(wanted)handler.postDelayed(this,750)
        }
    }
    private fun connect(){
        val context=app?:return
        if(binding||preparing||remote!=null||!wanted)return
        if(!PrivilegedShell.available()){status.value=tr("USB 全局触控板等待 Shizuku 授权", "Global USB touchpad waiting for Shizuku authorization");return}
        preparing=true;val gen=epoch
        scope.launch {try{ShizukuServiceBootstrap.prepare(context)}finally{handler.post {
            if(gen==epoch){preparing=false;if(wanted&&enabled()&&PrivilegedShell.available())bind(context)}
        }}}
    }
    private fun bind(context:Context){
        if(binding||remote!=null)return
        binding=true;bindAt=SystemClock.uptimeMillis();val gen=++epoch
        val version=context.packageManager.getPackageInfo(context.packageName,0).lastUpdateTime
        val a=Shizuku.UserServiceArgs(ComponentName(context.packageName,UsbPointerUserService::class.java.name))
            .daemon(false).processNameSuffix("usb_pointer").tag("sunshine-usb-pointer").version((version xor (version ushr 32)).toInt())
        val c=object:ServiceConnection {
            override fun onServiceConnected(n:ComponentName,b:IBinder){handler.post {
                if(gen!=epoch||!wanted||!enabled())return@post
                try{
                    val svc=IUsbPointerService.Stub.asInterface(b)
                    b.linkToDeath({handler.post{if(gen==epoch)disconnect()}},0)
                    remote=svc;svc.start(owner,identities(),rotation());binding=false
                }catch(_:Exception){disconnect()}
            }}
            override fun onServiceDisconnected(n:ComponentName){handler.post{if(gen==epoch)disconnect()}}
        }
        args=a;connection=c
        try{Shizuku.bindUserService(a,c)}catch(_:Exception){disconnect()}
    }
    private fun disconnect(){
        ++epoch;binding=false;preparing=false
        val svc=remote;remote=null;runCatching{svc?.stop()}
        val a=args;val c=connection;args=null;connection=null
        if(a!=null&&c!=null)runCatching{Shizuku.unbindUserService(a,c,true)}
    }
}
