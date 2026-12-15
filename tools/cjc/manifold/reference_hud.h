// The reticle images are a separate UIManager GameObject. Fade its group
// without changing Show Reticle, gameplay indicators or menu opacity.
extern Object GameManager(Object);
extern Object String(const char *);
extern Object TypeByName(Object,Object);
extern Object ComponentOfType(Object,Object,Object);
extern Object AddComponent(Object,Object,Object);
extern void *Resolve(const char *);

static int paused(void) {
    Object manager=GameManager(0);
    if(!manager) return 1;
    // GameManager.IsPaused is the first IL2CPP static field.
    unsigned char *fields=*(unsigned char **)((char *)*(Object *)manager+0xb8);
    return fields && fields[0];
}

extern Object Prompts(Object);
extern Object Field(Object,const char *);
extern int Offset(Object);
extern const char *ClassName(Object);

// PromptController animates its own CanvasGroup. Track its last native
// opacity separately, so reversing the panorama never compounds the fade.
static void tutorial(float opacity) {
    static int offset;
    static float native,applied;
    static Object last;
    static void (*setAlpha)(Object,float);
    static float (*getAlpha)(Object);
    if(opacity>=1 && !last) return;
    Object prompts=Prompts(0);
    if(!prompts) return;
    if(!offset) {
        Object field=Field(*(Object *)prompts,"cgPrompts");
        if(!field) return;
        offset=Offset(field);
        setAlpha=Resolve("UnityEngine.CanvasGroup::set_alpha");
        getAlpha=Resolve("UnityEngine.CanvasGroup::get_alpha");
    }
    Object group=*(Object *)((char *)prompts+offset);
    if(!group || !setAlpha || !getAlpha) return;
    if(last!=group) {
        const char *name=ClassName(*(Object *)group);
        for(int i=0;i<12;i++) if(name[i]!="CanvasGroup"[i]) return;
    }
    float current=getAlpha(group);
    if(last!=group || current!=applied) native=current;
    applied=native*opacity;
    setAlpha(group,applied);
    last=opacity<1 ? group : 0;
}

static void hud(float opacity) {
    tutorial(opacity);
    static Object owner,group;
    static void (*alpha)(Object,float);
    if(opacity>=1 && !owner) return;
    Object ui=UI(0);
    Object images=ui ? *(Object *)((char *)ui+0x1b0) : 0;
    if(!images) return;
    if(owner!=images) {
        Object type=TypeByName(String("UnityEngine.CanvasGroup, UnityEngine.UIModule"),0);
        if(!type) return;
        group=ComponentOfType(images,type,0);
        if(!group) group=AddComponent(images,type,0);
        alpha=Resolve("UnityEngine.CanvasGroup::set_alpha");
        owner=images;
    }
    if(alpha && group) alpha(group,opacity);
    if(opacity>=1) owner=group=0;
}
