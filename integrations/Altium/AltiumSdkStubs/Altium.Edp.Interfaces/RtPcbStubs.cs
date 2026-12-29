using System;
using Basic;

namespace RT_PCB
{
    public enum TV6_Layer
    {
        eV6_TopLayer = 1,
        eV6_MidLayer1 = 2,
        eV6_MidLayer30 = 31,
        eV6_BottomLayer = 32,
        eV6_TopOverlay = 33,
        eV6_BottomOverlay = 34,
        eV6_TopPaste = 35,
        eV6_BottomPaste = 36,
        eV6_TopSolder = 37,
        eV6_BottomSolder = 38,
        eV6_InternalPlane1 = 39,
        eV6_InternalPlane16 = 54,
        eV6_KeepOutLayer = 56,
        eV6_MultiLayer = 74,
    }

    public enum TObjectId
    {
        eNoDimension = 0,
        ePadObject = 2,
        eViaObject = 3,
        eTrackObject = 4,
        eFillObject = 6,
        eNetObject = 8,
        eComponentObject = 9,
        ePolyObject = 10,
        eRegionObject = 11,
        eClassObject = 15,
        eRuleObject = 16,
    }

    public enum TDimensionKind
    {
        eNoDimension = 0,
    }

    public enum TObjectCreationMode
    {
        eCreate_Default = 0,
    }

    public enum TIterationMethod
    {
        eProcessAll = 0,
    }

    public enum TShape
    {
        eRounded = 1,
        eRectangular = 2,
        eOctagonal = 3,
        eRotatedRectShape = 8,
        eRoundedRectangular = 9,
    }

    public enum TRegionKind
    {
        eRegionKind_Copper = 0,
        eRegionKind_Cutout = 1,
        eRegionKind_NamedRegion = 2,
        eRegionKind_BoardCutout = 3,
    }

    public enum TRuleKind
    {
        eRule_Clearance = 0,
        eRule_MaxMinWidth = 2,
        eRule_RoutingViaStyle = 11,
        eRule_HoleToHoleClearance = 52,
        eRule_BoardOutlineClearance = 63,
    }

    public enum TClassMemberKind
    {
        eClassMemberKind_Net = 0,
    }

    public struct TObjectSet
    {
        public UInt32 RawData;
        public TObjectSet(TObjectId id) { RawData = 0; }
        public TObjectSet(TObjectId id1, TObjectId id2) { RawData = 0; }
        public TObjectSet(TObjectId id1, TObjectId id2, TObjectId id3) { RawData = 0; }
        public TObjectSet(params TObjectId[] ids) { RawData = 0; }
    }

    public enum TPolySegmentType
    {
        ePolySegmentLine = 0,
        ePolySegmentArc = 1,
    }

    public struct TPolySegment
    {
        public TPolySegmentType Kind;
        public int vx;
        public int vy;
        public int cx;
        public int cy;
        public int Radius;
        public double Angle1;
        public double Angle2;
    }

    public interface IPCB_Contour
    {
        int GetState_Count();
        int GetState_PointX(int index);
        int GetState_PointY(int index);
    }

    public interface IPCB_GeometricPolygon
    {
        int GetState_Count();
        IPCB_Contour GetState_Contour(int index);
    }

    public interface IPCB_Primitive
    {
        IntPtr I_ObjectAddress();
        TObjectId GetState_ObjectID();
        TV6_Layer GetState_Layer();
        void SetState_Layer(TV6_Layer layer);
        IPCB_Net GetState_Net();
        void SetState_Net(IPCB_Net net);
        bool GetState_Moveable();
        bool GetState_IsKeepout();
        void SetState_UserRouted(bool value);
        TCoordRect BoundingRectangle();
    }

    public interface IPCB_BoardIterator
    {
        void AddFilter_ObjectSet(TObjectSet filter);
        void AddFilter_LayerSet(object layers);
        void AddFilter_AllLayers();
        void AddFilter_Method(TIterationMethod method);
        void SetState_FilterAll();
        IPCB_Primitive FirstPCBObject();
        IPCB_Primitive NextPCBObject();
    }

    public interface IPCB_LayerObject
    {
        string GetState_LayerName();
        TV6_Layer V6_LayerID();
        bool GetState_UsedByPrims();
        bool IsInLayerStack();
    }

    public interface IPCB_LayerStack
    {
        int Count();
        IPCB_LayerObject LayerObject(TV6_Layer layer);
        IPCB_LayerObject FirstLayer();
        IPCB_LayerObject NextLayer(IPCB_LayerObject current);
        TV7_Layer GetState_TopSignalLayer();
        TV7_Layer GetState_BottomSignalLayer();
    }

    public interface IPCB_BoardOutline : IPCB_Primitive
    {
        int GetState_PointCount();
        TPolySegment GetState_Segments(int index);
        IPCB_GeometricPolygon BoardOutline_GeometricPolygon();
        int GetState_PointX(int index);
        int GetState_PointY(int index);
        void Invalidate();
    }

    public interface IPCB_Board
    {
        string GetState_FileName();
        IPCB_LayerStack GetState_LayerStack();
        IPCB_BoardOutline GetState_BoardOutline();
        IPCB_BoardIterator BoardIterator_Create();
        void BoardIterator_Destroy(ref IPCB_BoardIterator iterator);
        IntPtr I_ObjectAddress();
        void ConnectivelyValidateNets();
        void ViewManager_FullUpdate();
        void Update_PCBGraphicalView(bool a, bool b);
        void GraphicalView_ZoomRedraw();
        void GraphicallyInvalidate();
        void AddPCBObject(IPCB_Primitive obj);
        void RemovePCBObject(IPCB_Primitive obj);
        void DispatchMessage(IntPtr sender, IntPtr receiver, ushort message, IntPtr data);
        TCoordRect BoundingRectangle();
    }

    public interface IPCB_ServerInterface
    {
        IPCB_Board GetCurrentPCBBoard();
        IPCB_Primitive PCBObjectFactory(TObjectId objectId, TDimensionKind dimKind, TObjectCreationMode mode);
        void PreProcess();
        void PostProcess();
        void SendMessageToRobots(IntPtr sender, IntPtr receiver, ushort message, IntPtr data);
    }

    public interface IPCB_Net : IPCB_Primitive
    {
        string GetState_Name();
    }

    public interface IPCB_Text
    {
        string GetState_Text();
    }

    public interface IPCB_Component : IPCB_Primitive
    {
        IPCB_Text GetState_Name();
        string GetState_SourceDesignator();
        string GetState_Pattern();
        int GetState_XLocation();
        int GetState_YLocation();
        double GetState_Rotation();
        bool GetState_FlippedOnLayer();
        IPCB_BoardIterator GroupIterator_Create();
        void GroupIterator_Destroy(ref IPCB_BoardIterator iterator);
        TCoordRect BoundingRectangleNoNameComment();
    }

    public interface IPCB_Pad : IPCB_Primitive
    {
        string GetState_Name();
        int GetState_XLocation();
        int GetState_YLocation();
        double GetState_Rotation();
        int GetState_HoleSize();
        TShape GetState_TopShape();
        TShape GetState_MidShape();
        TShape GetState_BotShape();
        int GetState_TopXSize();
        int GetState_TopYSize();
        int GetState_MidXSize();
        int GetState_MidYSize();
        int GetState_BotXSize();
        int GetState_BotYSize();
        IPCB_Component GetState_Component();
    }

    public interface IPCB_Track : IPCB_Primitive
    {
        int GetState_X1();
        void SetState_X1(int v);
        int GetState_Y1();
        void SetState_Y1(int v);
        int GetState_X2();
        void SetState_X2(int v);
        int GetState_Y2();
        void SetState_Y2(int v);
        int GetState_Width();
        void SetState_Width(int v);
    }

    public interface IPCB_Via : IPCB_Primitive
    {
        int GetState_XLocation();
        void SetState_XLocation(int v);
        int GetState_YLocation();
        void SetState_YLocation(int v);
        int GetState_Size();
        void SetState_Size(int v);
        int GetState_HoleSize();
        void SetState_HoleSize(int v);
        TV7_Layer GetState_LowLayer();
        void SetState_LowLayer(TV7_Layer layer);
        TV7_Layer GetState_HighLayer();
        void SetState_HighLayer(TV7_Layer layer);
    }

    public interface IPCB_Fill : IPCB_Primitive
    {
        int GetState_X1Location();
        int GetState_Y1Location();
        int GetState_X2Location();
        int GetState_Y2Location();
        double GetState_Rotation();
    }

    public interface IPCB_Region : IPCB_Primitive
    {
        TRegionKind GetState_Kind();
        IPCB_Contour GetMainContour();
    }

    public interface IPCB_Polygon : IPCB_Primitive
    {
        string GetState_Name();
        bool GetState_Poured();
        void SetState_Poured(bool value);
        void Rebuild();
    }

    public interface IPCB_ObjectClass : IPCB_Primitive
    {
        TClassMemberKind GetState_MemberKind();
        string GetState_Name();
        int GetState_Count();
        string GetState_MemberName(int index);
    }

    public interface IPCB_Rule : IPCB_Primitive
    {
        TRuleKind GetState_RuleKind();
        string GetState_Name();
        string GetState_Scope1Expression();
    }

    public interface IPCB_ClearanceConstraint : IPCB_Rule
    {
        int GetState_Gap();
    }

    public interface IPCB_MaxMinWidthConstraint : IPCB_Rule
    {
        int GetState_MinLimit();
        int GetState_MaxLimit();
        int GetState_PreferedWidth();
    }

    public interface IPCB_RoutingViaStyleRule : IPCB_Rule
    {
        int GetState_PreferedWidth();
        int GetState_PreferedHoleWidth();
        int GetState_MinWidth();
        int GetState_MinHoleWidth();
    }

    public interface IPCB_BoardOutlineClearanceConstraint : IPCB_Rule
    {
        int GetState_Gap();
    }

    public interface IPCB_HoleToHoleClearanceRule : IPCB_Rule
    {
        int GetState_Gap();
    }
}
