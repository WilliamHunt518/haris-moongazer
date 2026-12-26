#include "Place.h"

#include "Components/InstancedStaticMeshComponent.h"
#include "Engine/StaticMesh.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Misc/FileHelper.h"
#include "PhysicsEngine/BodySetup.h"
#include "ProceduralMeshComponent.h"
#include "Serialization/MemoryReader.h"

namespace
{
	// As HARIS has it (tools/world/make_world.py, server/web/app/flight/sketch.js)
	constexpr double MetresPerDegree = 111320.0;

	template <typename T>
	void ReadRaw(FMemoryReader& In, TArray<T>& Out, uint32 Count)
	{
		if (In.IsError() || static_cast<int64>(Count) * static_cast<int64>(sizeof(T)) > In.TotalSize() - In.Tell())
		{
			In.SetError();
			return;
		}
		Out.SetNumUninitialized(static_cast<int32>(Count));
		In.Serialize(Out.GetData(), static_cast<int64>(Count) * static_cast<int64>(sizeof(T)));
	}
}

APlace::APlace()
{
	PrimaryActorTick.bCanEverTick = false;
	Mesh = CreateDefaultSubobject<UProceduralMeshComponent>(TEXT("Mesh"));
	Mesh->bUseAsyncCooking = true;
	Mesh->SetCustomDepthStencilValue(Ground);
	Mesh->SetCastShadow(false);
	RootComponent = Mesh;
}

UMaterialInterface* APlace::Coloured(const FLinearColor& Colour)
{
	// The engine's plain material, whose colour can be set. Real grass, tarmac and brick come later
	UMaterialInterface* Plain = LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial"));
	UMaterialInstanceDynamic* Material = UMaterialInstanceDynamic::Create(Plain, this);
	Material->SetVectorParameterValue(TEXT("Color"), Colour);
	return Material;
}

UMaterialInterface* APlace::Look(const FString& Name, const FLinearColor& Colour)
{
	const FString File = Name.Left(1).ToUpper() + Name.Mid(1);
	UMaterialInterface* Made = LoadObject<UMaterialInterface>(nullptr, *FString::Printf(TEXT("/Game/Look/%s.%s"), *File, *File), nullptr, LOAD_NoWarn);
	if (!Made)
	{
		return Coloured(Colour);
	}
	UMaterialInstanceDynamic* Material = UMaterialInstanceDynamic::Create(Made, this);
	CanBeWet.Add(Material);
	return Material;
}

void APlace::SetWet(float Wet)
{
	for (UMaterialInstanceDynamic* Material : CanBeWet)
	{
		Material->SetScalarParameterValue(TEXT("Wet"), Wet); // the water has no such setting, which does no harm
	}
}

UProceduralMeshComponent* APlace::Part(const FString& What)
{
	const TArray<FString> Names = { TEXT("ground"), TEXT("road"), TEXT("track"), TEXT("water"), TEXT("wall"), TEXT("roof") }; // as EKind
	const int32 Kind = Names.Find(What);
	if (Kind <= 0)
	{
		return Mesh;
	}
	TObjectPtr<UProceduralMeshComponent>& Component = Parts.FindOrAdd(What);
	if (!Component)
	{
		Component = NewObject<UProceduralMeshComponent>(this);
		Component->bUseAsyncCooking = true;
		Component->SetCustomDepthStencilValue(Kind + 1);
		Component->SetCastShadow(Kind + 1 >= Wall); // the rest lies flat on the ground, and is large: a lot of work for nothing
		Component->SetupAttachment(RootComponent);
		Component->RegisterComponent();
	}
	return Component;
}

UInstancedStaticMeshComponent* APlace::Instances(UStaticMesh* Shape, bool bBlocksView)
{
	UInstancedStaticMeshComponent* Component = NewObject<UInstancedStaticMeshComponent>(this);
	Component->SetStaticMesh(Shape);
	Component->SetCollisionEnabled(bBlocksView ? ECollisionEnabled::QueryOnly : ECollisionEnabled::NoCollision);
	Component->SetupAttachment(RootComponent);
	Component->RegisterComponent();
	return Component;
}

bool APlace::Load(const FString& File, FString& Why)
{
	TArray<uint8> Bytes;
	if (!FFileHelper::LoadFileToArray(Bytes, *File))
	{
		Why = FString::Printf(TEXT("No place at %s. Make one with tools/world/make_world.py"), *File);
		return false;
	}
	FMemoryReader In(Bytes);
	TArray<uint8> Magic;
	ReadRaw(In, Magic, 8);
	if (In.IsError() || FMemory::Memcmp(Magic.GetData(), "HARISWD2", 8) != 0)
	{
		Why = File + TEXT(" isn't a place, or is from another version of make_world.py");
		return false;
	}
	uint32 Side = 0;
	In << CentreLat << CentreLng << Side << Step << Edge;
	ReadRaw(In, Heights, Side * Side);

	struct FTree { float X, Y, Ground, Height, Crown; };
	uint32 TreeCount = 0;
	In << TreeCount;
	TArray<FTree> Grown;
	ReadRaw(In, Grown, TreeCount);

	// Where the ground is woodland: under the crowns, and between those that nearly touch. From 0 to 1 at each post
	Wood.SetNumZeroed(Heights.Num());
	for (const FTree& T : Grown)
	{
		Trees.Add(FVector(T.X, T.Y, T.Crown));
		Tops.Add(T.Ground + T.Height);
		// where the posts are far apart, at least the nearest
		const double Reach = FMath::Max((T.Crown + 450) / Step, 1.2), C = (T.X - Edge) / Step, R = (T.Y - Edge) / Step;
		for (int32 I = FMath::Max(0, FMath::CeilToInt32(R - Reach)); I <= FMath::Min<int32>(Side - 1, FMath::FloorToInt32(R + Reach)); ++I)
		{
			for (int32 J = FMath::Max(0, FMath::CeilToInt32(C - Reach)); J <= FMath::Min<int32>(Side - 1, FMath::FloorToInt32(C + Reach)); ++J)
			{
				float& Here = Wood[I * Side + J];
				Here = FMath::Min(1.f, Here + 0.5f * static_cast<float>(1 - FMath::Square(FMath::Min(1.0, FVector2D(J - C, I - R).Size() / Reach))));
			}
		}
	}

	uint32 Sections = 0;
	In << Sections;
	for (uint32 S = 0; S < Sections && !In.IsError(); ++S)
	{
		uint32 NameLength = 0, PointCount = 0, CornerCount = 0;
		TArray<uint8> Name;
		FLinearColor Colour;
		In << NameLength;
		ReadRaw(In, Name, NameLength);
		In << Colour.R << Colour.G << Colour.B << PointCount << CornerCount;
		TArray<FVector3f> Points, Facing;
		TArray<FVector4f> Paint; // for the materials of the buildings
		TArray<int32> Corners;
		ReadRaw(In, Points, PointCount);
		ReadRaw(In, Facing, PointCount);
		ReadRaw(In, Paint, PointCount);
		ReadRaw(In, Corners, CornerCount);
		if (In.IsError())
		{
			break;
		}
		TArray<FVector> Vertices, Normals;
		Vertices.Reserve(Points.Num());
		Normals.Reserve(Points.Num());
		for (int32 I = 0; I < Points.Num(); ++I)
		{
			Vertices.Add(FVector(Points[I]));
			Normals.Add(FVector(Facing[I]));
		}
		const FString What(NameLength, reinterpret_cast<const ANSICHAR*>(Name.GetData()));
		// Only buildings can hide a target from the camera, apart from trees
		const bool bBuilding = What == TEXT("wall") || What == TEXT("roof");
		TArray<FLinearColor> Tints;
		TArray<FVector2D> Along;
		if (bBuilding)
		{
			for (const FVector4f& P : Paint)
			{
				Along.Add(FVector2D(P.X, P.Y));
				Tints.Add(FLinearColor(P.Z, P.W, 0));
			}
		}
		if (What == TEXT("ground"))
		{
			Tints.Reserve(Points.Num());
			for (const FVector3f& Point : Points)
			{
				const int32 J = FMath::Clamp(FMath::RoundToInt32((Point.X - Edge) / Step), 0, static_cast<int32>(Side) - 1);
				const int32 I = FMath::Clamp(FMath::RoundToInt32((Point.Y - Edge) / Step), 0, static_cast<int32>(Side) - 1);
				Tints.Add(FLinearColor(Wood[I * Side + J], 0, 0));
			}
		}
		if (What == TEXT("wall"))
		{
			Walls.Append(Vertices);
		}
		if (What == TEXT("roof") || What == TEXT("water"))
		{
			Cover(Vertices, Corners);
		}
		UProceduralMeshComponent* On = Part(What);
		On->CreateMeshSection_LinearColor(static_cast<int32>(S), Vertices, Corners, Normals, Along, Tints, TArray<FProcMeshTangent>(), bBuilding, false);
		On->SetMaterial(static_cast<int32>(S), Look(What, Colour));
	}
	if (In.IsError() || Side < 2)
	{
		Why = File + TEXT(" is cut short. Make it again");
		Mesh->ClearAllMeshSections();
		for (const auto& [What, On] : Parts)
		{
			On->ClearAllMeshSections();
		}
		Heights.Empty();
		return false;
	}
	Posts = static_cast<int32>(Side);
	Beyond();
	// To see what each costs
	FString Without;
	FParse::Value(FCommandLine::Get(), TEXT("Without="), Without, false);
	const auto Leave = [&](const TCHAR* What, std::initializer_list<const TCHAR*> Names)
	{
		for (const TCHAR* Name : Names)
		{
			if (Without.Contains(What) && Parts.Contains(Name))
			{
				Parts[Name]->SetVisibility(false);
			}
		}
	};
	Leave(TEXT("buildings"), { TEXT("wall"), TEXT("roof") });
	Leave(TEXT("roads"), { TEXT("road"), TEXT("track") });
	if (Without.Contains(TEXT("ground")))
	{
		Mesh->SetVisibility(false);
	}
	if (Without.Contains(TEXT("trees")))
	{
		return true;
	}

	// The trees of Tools/make_look.py, stretched to the height and crown of each. Which one, and which way round, is by chance
	TArray<UStaticMesh*> Kinds;
	for (int32 Kind = 0; Kind < 4; ++Kind)
	{
		if (UStaticMesh* Made = LoadObject<UStaticMesh>(nullptr, *FString::Printf(TEXT("/Game/Look/Tree%d.Tree%d"), Kind, Kind), nullptr, LOAD_NoWarn))
		{
			Kinds.Add(Made);
		}
	}
	TArray<TArray<FTransform>> Leafy;
	Leafy.SetNum(Kinds.Num());
	FRandomStream Chance(1);
	// The engine's shapes are 100 cm across, with the middle at 0
	TArray<FTransform> Crowns, Trunks;
	// In a large place one stands for a piece of wood 50 m across. Drawn as one it would be a flat umbrella, so it is a few of its height
	TArray<FTree> Drawn;
	for (const FTree& T : Grown)
	{
		if (T.Crown < 1500)
		{
			Drawn.Add(T);
			continue;
		}
		constexpr int32 Few = 8;
		for (int32 I = 0; I < Few; ++I)
		{
			const double Away = 0.9 * T.Crown * FMath::Sqrt((I + 0.5) / Few), Turn = 2.4 * I + 0.4 * T.X; // as the seeds of a sunflower
			FTree One = T;
			One.X += Away * FMath::Cos(Turn);
			One.Y += Away * FMath::Sin(Turn);
			One.Ground = GroundAt(One.X, One.Y);
			One.Height *= Chance.FRandRange(0.8f, 1.15f);
			One.Crown = FMath::Clamp(0.55f * One.Height, 250.f, 0.42f * T.Crown);
			Drawn.Add(One);
		}
	}
	for (const FTree& T : Drawn)
	{
		if (!Kinds.IsEmpty())
		{
			const int32 Kind = Chance.RandHelper(Kinds.Num());
			Leafy[Kind].Add(FTransform(FRotator(0, Chance.FRandRange(0.f, 360.f), 0), FVector(T.X, T.Y, T.Ground), FVector(T.Crown / 350, T.Crown / 350, T.Height / 1500)));
		}
		Crowns.Add(FTransform(FRotator::ZeroRotator, FVector(T.X, T.Y, T.Ground + T.Height * 0.6), FVector(T.Crown / 50, T.Crown / 50, T.Height * 0.8 / 100)));
		Trunks.Add(FTransform(FRotator::ZeroRotator, FVector(T.X, T.Y, T.Ground + T.Height * 0.15), FVector(0.004 * T.Height / 20, 0.004 * T.Height / 20, T.Height * 0.4 / 100)));
	}
	// What a tree hides from the camera is what is drawn of it: each leaf can be hit
	for (int32 Kind = 0; Kind < Kinds.Num(); ++Kind)
	{
		Instances(Kinds[Kind], true)->AddInstances(Leafy[Kind], false);
	}
	if (Kinds.IsEmpty())
	{
		UInstancedStaticMeshComponent* Plain = Instances(LoadObject<UStaticMesh>(nullptr, TEXT("/Engine/BasicShapes/Sphere.Sphere")), true);
		Plain->SetMaterial(0, Coloured(FLinearColor(0.035f, 0.09f, 0.02f)));
		Plain->AddInstances(Crowns, false);
		UInstancedStaticMeshComponent* Stems = Instances(LoadObject<UStaticMesh>(nullptr, TEXT("/Engine/BasicShapes/Cylinder.Cylinder")), false);
		Stems->SetMaterial(0, Coloured(FLinearColor(0.08f, 0.05f, 0.03f)));
		Stems->AddInstances(Trunks, false);
	}
	return true;
}

void APlace::Beyond()
{
	double Sum = 0, Woods = 0;
	for (int32 I = 0; I < Heights.Num(); ++I)
	{
		Sum += Heights[I];
		Woods += Wood[I];
	}
	Outland = Sum / Heights.Num();
	// Round the edge, post by post, and outwards in ever longer steps
	const double Rows[] = { 0, 1000, 2500, 5000, 10000, 20000, 40000, 70000, 100000, 140000, 200000, 500000, 1500000, 6000000 };
	const int32 Round = 4 * (Posts - 1);
	TArray<FVector> Vertices, Normals;
	TArray<FLinearColor> Tints;
	TArray<int32> Corners;
	for (int32 R = 0; R < UE_ARRAY_COUNT(Rows); ++R)
	{
		for (int32 I = 0; I <= Round; ++I)
		{
			const int32 Side = I / (Posts - 1) % 4, Along = I % (Posts - 1);
			const double A = Edge + Along * Step, B = -Edge;
			const FVector2D On = Side == 0 ? FVector2D(A, -B) : Side == 1 ? FVector2D(B, A) : Side == 2 ? FVector2D(-A, B) : FVector2D(-B, -A);
			const FVector2D P = On * (1 + Rows[R] / B);
			const auto High = [&](double X, double Y) { return GroundAt(X, Y); };
			Vertices.Add(FVector(P, High(P.X, P.Y)));
			Normals.Add(FVector(High(P.X - 500, P.Y) - High(P.X + 500, P.Y), High(P.X, P.Y - 500) - High(P.X, P.Y + 500), 1000).GetSafeNormal());
			const int32 J = FMath::Clamp(FMath::RoundToInt32((On.X - Edge) / Step), 0, Posts - 1), K = FMath::Clamp(FMath::RoundToInt32((On.Y - Edge) / Step), 0, Posts - 1);
			Tints.Add(FLinearColor(FMath::Lerp(Wood[K * Posts + J], static_cast<float>(Woods / Heights.Num()), FMath::Min(1.f, static_cast<float>(Rows[R] / 5000))), 0, 0));
			if (R > 0 && I > 0)
			{
				const int32 N = Vertices.Num() - 1, L = N - 1, U = N - Round - 1, V = U - 1;
				Corners.Append({ N, L, U, L, V, U });
			}
		}
	}
	UProceduralMeshComponent* On = NewObject<UProceduralMeshComponent>(this);
	On->SetCustomDepthStencilValue(Ground);
	On->SetCastShadow(false);
	On->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	On->SetupAttachment(RootComponent);
	On->RegisterComponent();
	On->CreateMeshSection_LinearColor(0, Vertices, Corners, Normals, TArray<FVector2D>(), Tints, TArray<FProcMeshTangent>(), false);
	On->SetMaterial(0, Look(TEXT("ground"), FLinearColor(0.09f, 0.17f, 0.05f)));
}

void APlace::MakeFlat(double Lat, double Lng)
{
	CentreLat = Lat;
	CentreLng = Lng;
	const double Half = 6000000;
	const TArray<FVector> Vertices = { FVector(-Half, -Half, 0), FVector(Half, -Half, 0), FVector(Half, Half, 0), FVector(-Half, Half, 0) };
	const TArray<FVector> Normals = { FVector::UpVector, FVector::UpVector, FVector::UpVector, FVector::UpVector };
	const TArray<int32> Corners = { 0, 2, 1, 0, 3, 2 };
	Mesh->CreateMeshSection_LinearColor(0, Vertices, Corners, Normals, TArray<FVector2D>(), TArray<FLinearColor>(), TArray<FProcMeshTangent>(), false);
	Mesh->SetMaterial(0, Look(TEXT("ground"), FLinearColor(0.09f, 0.17f, 0.05f)));
}

FVector APlace::Locate(double Lat, double Lng, double Height, bool bFast) const
{
	const double X = (Lng - CentreLng) * MetresPerDegree * FMath::Cos(FMath::DegreesToRadians(CentreLat)) * 100;
	const double Y = (CentreLat - Lat) * MetresPerDegree * 100;
	return Raise(X, Y, Height, bFast);
}

FVector APlace::Raise(double X, double Y, double Height, bool bFast) const
{
	const double Here = GroundAt(X, Y);
	if (!bFast)
	{
		return FVector(X, Y, Here + Height * 100);
	}
	double Mean = 0;
	for (int32 I = 0; I < 49; ++I)
	{
		Mean += GroundAt(X + (I % 7 - 3) * 8000, Y + (I / 7 - 3) * 8000) / 49;
	}
	return FVector(X, Y, FMath::Max(Mean + Height * 100, Here + FMath::Min(Height * 100, 2500)));
}

void APlace::Whereabouts(const FVector& At, double& Lat, double& Lng, double& Height) const
{
	Lng = CentreLng + At.X / (MetresPerDegree * FMath::Cos(FMath::DegreesToRadians(CentreLat)) * 100);
	Lat = CentreLat - At.Y / (MetresPerDegree * 100);
	Height = (At.Z - GroundAt(At.X, At.Y)) / 100;
}

void APlace::Cover(const TArray<FVector>& Vertices, const TArray<int32>& Corners)
{
	// Square metres, or larger ones for a large place
	Grain = FMath::Max(100.0, Step / 5.0);
	const int32 Side = FMath::CeilToInt32(-2 * Edge / Grain);
	if (Covered.IsEmpty())
	{
		Covered.Init(false, Side * Side);
	}
	for (int32 I = 0; I + 2 < Corners.Num(); I += 3)
	{
		// Seen from above, in squares from the north-west corner
		FVector2D P[3];
		for (int32 K = 0; K < 3; ++K)
		{
			P[K] = (FVector2D(Vertices[Corners[I + K]]) - FVector2D(Edge)) / Grain;
		}
		const double Area = FVector2D::CrossProduct(P[1] - P[0], P[2] - P[0]);
		if (FMath::Abs(Area) < 1e-6)
		{
			continue;
		}
		const int32 Top = FMath::Max(0, FMath::FloorToInt32(FMath::Min3(P[0].Y, P[1].Y, P[2].Y))), Bottom = FMath::Min(Side - 1, FMath::FloorToInt32(FMath::Max3(P[0].Y, P[1].Y, P[2].Y)));
		const int32 Left = FMath::Max(0, FMath::FloorToInt32(FMath::Min3(P[0].X, P[1].X, P[2].X))), Right = FMath::Min(Side - 1, FMath::FloorToInt32(FMath::Max3(P[0].X, P[1].X, P[2].X)));
		for (int32 R = Top; R <= Bottom; ++R)
		{
			for (int32 C = Left; C <= Right; ++C)
			{
				const FVector2D At(C + 0.5, R + 0.5);
				const double U = FVector2D::CrossProduct(P[1] - P[0], At - P[0]) / Area, V = FVector2D::CrossProduct(P[2] - P[1], At - P[1]) / Area;
				if (U >= 0 && V >= 0 && U + V <= 1)
				{
					Covered[R * Side + C] = true;
				}
			}
		}
	}
}

bool APlace::IsCovered(double X, double Y) const
{
	const int32 Side = FMath::CeilToInt32(-2 * Edge / Grain), C = FMath::FloorToInt32((X - Edge) / Grain), R = FMath::FloorToInt32((Y - Edge) / Grain);
	return !Covered.IsEmpty() && C >= 0 && R >= 0 && C < Side && R < Side && Covered[R * Side + C];
}

double APlace::WoodAt(double X, double Y) const
{
	if (Wood.IsEmpty())
	{
		return 0;    // flat ground, for a scenario without a place
	}
	const int32 J = FMath::Clamp(FMath::RoundToInt32((X - Edge) / Step), 0, Posts - 1), I = FMath::Clamp(FMath::RoundToInt32((Y - Edge) / Step), 0, Posts - 1);
	return Wood[I * Posts + J];
}

bool APlace::IsReady() const
{
	for (const TCHAR* What : { TEXT("wall"), TEXT("roof") })
	{
		const TObjectPtr<UProceduralMeshComponent>* On = Parts.Find(What);
		if (On && (!(*On)->ProcMeshBodySetup || (*On)->ProcMeshBodySetup->TriMeshGeometries.IsEmpty()))
		{
			return false;
		}
	}
	return true;
}

const FVector* APlace::Nearest(const TArray<FVector>& Of, const FVector2D& To) const
{
	const FVector* Best = nullptr;
	double Least = UE_BIG_NUMBER;
	for (const FVector& One : Of)
	{
		const double Far = FVector2D::DistSquared(FVector2D(One), To);
		if (Far < Least)
		{
			Least = Far;
			Best = &One;
		}
	}
	return Best;
}

double APlace::GroundAt(double X, double Y) const
{
	if (Posts < 2)
	{
		return 0;
	}
	const double Out = FMath::Max(FMath::Abs(X), FMath::Abs(Y)) + Edge; // Edge is negative
	if (Out > 0)
	{
		const double In = -Edge / (Out - Edge);
		// As it is at the edge, but evened out along it, or every bump there would become a long ridge
		const FVector2D On = FVector2D(X, Y) * In * 0.999999, Along = FMath::Abs(X) > FMath::Abs(Y) ? FVector2D(0, 1) : FVector2D(1, 0);
		const double Most = -Edge * 0.999999, Wide = FMath::Min(0.2 * Out, 15000.0);
		double High = 0;
		for (int32 I = -3; I <= 3; ++I)
		{
			const FVector2D P = (On + Along * I * Wide / 3).ClampAxes(-Most, Most);
			High += GroundAt(P.X, P.Y) / 7;
		}
		return FMath::Lerp(High, Outland, FMath::SmoothStep(0.0, 200000.0, Out));
	}
	double C = FMath::Clamp((X - Edge) / Step, 0.0, Posts - 1.0), R = FMath::Clamp((Y - Edge) / Step, 0.0, Posts - 1.0);
	const int32 J = FMath::Min(static_cast<int32>(C), Posts - 2), I = FMath::Min(static_cast<int32>(R), Posts - 2);
	C -= J;
	R -= I;
	const double NW = Heights[I * Posts + J], NE = Heights[I * Posts + J + 1], SW = Heights[(I + 1) * Posts + J], SE = Heights[(I + 1) * Posts + J + 1];
	return C > R ? NW + (NE - NW) * C + (SE - NE) * R : NW + (SW - NW) * R + (SE - SW) * C;
}
