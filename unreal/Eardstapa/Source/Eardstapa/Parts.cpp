#include "Parts.h"

#include "Components/StaticMeshComponent.h"
#include "Engine/StaticMesh.h"
#include "GameFramework/Actor.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Place.h"
#include "ProceduralMeshComponent.h"

namespace Parts
{
const TCHAR* const Cube = TEXT("/Engine/BasicShapes/Cube.Cube");
const TCHAR* const Ball = TEXT("/Engine/BasicShapes/Sphere.Sphere");
const TCHAR* const Drum = TEXT("/Engine/BasicShapes/Cylinder.Cylinder");

UStaticMeshComponent* Add(USceneComponent* Under, int32 Kind, const TCHAR* Shape, const FVector& At, const FVector& Metres, const FLinearColor& Colour, const FRotator& Turn)
{
	UStaticMeshComponent* Component = NewObject<UStaticMeshComponent>(Under->GetOwner());
	Component->SetStaticMesh(LoadObject<UStaticMesh>(nullptr, Shape));
	UMaterialInstanceDynamic* Material = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), Component);
	Material->SetVectorParameterValue(TEXT("Color"), Colour);
	Component->SetMaterial(0, Material);
	Component->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Component->SetCustomDepthStencilValue(Kind);
	Component->SetupAttachment(Under);
	Component->SetRelativeLocationAndRotation(At * 100, Turn);
	Component->SetRelativeScale3D(Metres);
	Component->RegisterComponent();
	return Component;
}

UStaticMeshComponent* Rod(USceneComponent* Under, int32 Kind, const FVector& From, const FVector& To, double Thick, const FLinearColor& Colour)
{
	return Add(Under, Kind, Drum, (From + To) / 2, FVector(Thick, Thick, FVector::Dist(From, To)), Colour, FRotationMatrix::MakeFromZ(To - From).Rotator());
}

UProceduralMeshComponent* Prism(USceneComponent* Under, int32 Kind, const TArray<FVector2D>& Outline, double Low, double High, const FLinearColor& Colour, const FVector& Middle)
{
	double Down = Outline[0].Y, Up = Down;
	for (const FVector2D& P : Outline)
	{
		Down = FMath::Min(Down, P.Y);
		Up = FMath::Max(Up, P.Y);
	}
	TArray<FVector> Ends[2]; // left and right
	FVector Core = FVector::ZeroVector;
	for (const FVector2D& P : Outline)
	{
		const double Half = FMath::Lerp(Low, High, (P.Y - Down) / FMath::Max(1e-6, Up - Down));
		Ends[0].Add((FVector(P.X, -Half, P.Y) - Middle) * 100);
		Ends[1].Add((FVector(P.X, Half, P.Y) - Middle) * 100);
		Core += (Ends[0].Last() + Ends[1].Last()) / (2 * Outline.Num());
	}
	TArray<FVector> Vertices, Normals;
	TArray<int32> Corners;
	const auto Face = [&](const TArray<FVector>& Points)
	{
		FVector Normal = ((Points[1] - Points[0]) ^ (Points[2] - Points[0])).GetSafeNormal();
		const bool bOut = (Normal | (Points[0] - Core)) > 0;
		const int32 First = Vertices.Num();
		for (const FVector& Point : Points)
		{
			Vertices.Add(Point);
			Normals.Add(bOut ? Normal : -Normal);
		}
		for (int32 I = 2; I < Points.Num(); ++I)
		{
			Corners.Append({ First, First + (bOut ? I : I - 1), First + (bOut ? I - 1 : I) }); // clockwise from outside
		}
	};
	Face(Ends[0]);
	Face(Ends[1]);
	for (int32 I = 0; I < Outline.Num(); ++I)
	{
		const int32 J = (I + 1) % Outline.Num();
		Face({ Ends[0][I], Ends[0][J], Ends[1][J], Ends[1][I] });
	}
	UProceduralMeshComponent* Mesh = NewObject<UProceduralMeshComponent>(Under->GetOwner());
	Mesh->SetupAttachment(Under);
	Mesh->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Mesh->SetCustomDepthStencilValue(Kind);
	Mesh->RegisterComponent();
	Mesh->CreateMeshSection_LinearColor(0, Vertices, Corners, Normals, TArray<FVector2D>(), TArray<FLinearColor>(), TArray<FProcMeshTangent>(), false);
	UMaterialInstanceDynamic* Paint = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), Mesh);
	Paint->SetVectorParameterValue(TEXT("Color"), Colour);
	Mesh->SetMaterial(0, Paint);
	return Mesh;
}

static double Curve(double A, double B, double C, double D, double T)
{
	return 0.5 * (2 * B + (C - A) * T + (2 * A - 5 * B + 4 * C - D) * T * T + (3 * B - A - 3 * C + D) * T * T * T);
}

FVector Skin(const TArray<FRing>& Rings, double X, double Angle, double Out)
{
	int32 I = 0;
	while (I < Rings.Num() - 2 && X < Rings[I + 1].X)
	{
		++I;
	}
	const FRing &B = Rings[I], &C = Rings[I + 1], &A = Rings[FMath::Max(0, I - 1)], &D = Rings[FMath::Min(Rings.Num() - 1, I + 2)];
	const double T = FMath::Clamp((B.X - X) / (B.X - C.X), 0.0, 1.0);
	const double W = FMath::Max(0.01, Curve(A.W, B.W, C.W, D.W, T)) + Out, H = FMath::Max(0.01, Curve(A.H, B.H, C.H, D.H, T)) + Out;
	const double Sin = FMath::Sin(FMath::DegreesToRadians(Angle)), Cos = FMath::Cos(FMath::DegreesToRadians(Angle));
	// A little squarer than an ellipse
	return FVector(X, W * FMath::Sign(Sin) * FMath::Pow(FMath::Abs(Sin), 0.85), Curve(A.Z, B.Z, C.Z, D.Z, T) + H * FMath::Sign(Cos) * FMath::Pow(FMath::Abs(Cos), 0.85));
}

UProceduralMeshComponent* Loft(USceneComponent* Under, int32 Kind, const TArray<FRing>& Rings, double Front, double Back, double From, double To, double Out, const FLinearColor& Colour, const FVector& Middle, bool bInside)
{
	const int32 Long = FMath::Max(3, FMath::CeilToInt32((Front - Back) / 0.12)), Round = FMath::Max(2, FMath::CeilToInt32((To - From) / 10));
	TArray<FVector> Vertices, Normals;
	TArray<int32> Corners;
	for (int32 I = 0; I <= Long; ++I)
	{
		for (int32 J = 0; J <= Round; ++J)
		{
			const double X = FMath::Lerp(Front, Back, static_cast<double>(I) / Long), Angle = FMath::Lerp(From, To, static_cast<double>(J) / Round);
			const FVector Here = Skin(Rings, X, Angle, Out);
			const FVector Ahead = Skin(Rings, FMath::Min(X + 0.03, Rings[0].X), Angle, Out) - Skin(Rings, FMath::Max(X - 0.03, Rings.Last().X), Angle, Out);
			const FVector Around = Skin(Rings, X, Angle + 3, Out) - Skin(Rings, X, Angle - 3, Out);
			FVector Normal = (Ahead ^ Around).GetSafeNormal(UE_SMALL_NUMBER, FVector::ForwardVector);
			const FVector Core(X, 0, Skin(Rings, X, 90).Z);
			if ((Normal | (Here - Core)) < 0)
			{
				Normal = -Normal;
			}
			Vertices.Add((Here - Middle) * 100);
			Normals.Add(bInside ? -Normal : Normal);
			if (I > 0 && J > 0)
			{
				const int32 N = Vertices.Num() - 1, L = N - 1, U = N - Round - 1, V = U - 1;
				for (const FIntVector& T : { FIntVector(N, L, U), FIntVector(L, V, U) })
				{
					// The engine sees a corner from the side where (C - A) x (B - A) points
					const bool bRight = (((Vertices[T.Z] - Vertices[T.X]) ^ (Vertices[T.Y] - Vertices[T.X])) | Normals[T.X]) > 0;
					Corners.Append({ T.X, bRight ? T.Y : T.Z, bRight ? T.Z : T.Y });
				}
			}
		}
	}
	UProceduralMeshComponent* Mesh = NewObject<UProceduralMeshComponent>(Under->GetOwner());
	Mesh->SetupAttachment(Under);
	Mesh->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Mesh->SetCustomDepthStencilValue(Kind);
	Mesh->RegisterComponent();
	Mesh->CreateMeshSection_LinearColor(0, Vertices, Corners, Normals, TArray<FVector2D>(), TArray<FLinearColor>(), TArray<FProcMeshTangent>(), false);
	UMaterialInstanceDynamic* Paint = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), Mesh);
	Paint->SetVectorParameterValue(TEXT("Color"), Colour);
	Mesh->SetMaterial(0, Paint);
	return Mesh;
}

UProceduralMeshComponent* Fin(USceneComponent* Under, int32 Kind, const FVector& Root, double RootLong, const FVector& Tip, double TipLong, double Thick, const FLinearColor& Colour)
{
	const FVector Off = (FVector::ForwardVector ^ (Tip - Root)).GetSafeNormal();
	// Where along it, from the front, and how thick there
	const FVector2D Cut[] = { { 0, 0 }, { 0.06, 0.3 }, { 0.3, 0.5 }, { 0.65, 0.36 }, { 1, 0.02 }, { 0.65, -0.36 }, { 0.3, -0.5 }, { 0.06, -0.3 } };
	TArray<FVector> Vertices, Normals;
	TArray<int32> Corners;
	const auto Face = [&](const TArray<FVector>& Points, const FVector& Out)
	{
		const int32 First = Vertices.Num();
		FVector Normal = ((Points[1] - Points[0]) ^ (Points[2] - Points[0])).GetSafeNormal();
		const bool bOut = (Normal | Out) > 0;
		for (const FVector& Point : Points)
		{
			Vertices.Add(Point * 100);
			Normals.Add(bOut ? Normal : -Normal);
		}
		for (int32 I = 2; I < Points.Num(); ++I)
		{
			Corners.Append({ First, First + (bOut ? I : I - 1), First + (bOut ? I - 1 : I) });
		}
	};
	const auto At = [&](const FVector& Front, double Long, int32 I) { return Front - FVector(Cut[I].X * Long, 0, 0) + Off * Cut[I].Y * Thick * Long; };
	TArray<FVector> End;
	for (int32 I = 0; I < 8; ++I)
	{
		const int32 J = (I + 1) % 8;
		const FVector2D Side = Cut[I] + Cut[J];
		Face({ At(Root, RootLong, I), At(Root, RootLong, J), At(Tip, TipLong, J), At(Tip, TipLong, I) }, Off * Side.Y + FVector(0.05 * (1 - Side.X), 0, 0));
		End.Add(At(Tip, TipLong, I));
	}
	Face(End, Tip - Root);
	UProceduralMeshComponent* Mesh = NewObject<UProceduralMeshComponent>(Under->GetOwner());
	Mesh->SetupAttachment(Under);
	Mesh->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Mesh->SetCustomDepthStencilValue(Kind);
	Mesh->RegisterComponent();
	Mesh->CreateMeshSection_LinearColor(0, Vertices, Corners, Normals, TArray<FVector2D>(), TArray<FLinearColor>(), TArray<FProcMeshTangent>(), false);
	UMaterialInstanceDynamic* Paint = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), Mesh);
	Paint->SetVectorParameterValue(TEXT("Color"), Colour);
	Mesh->SetMaterial(0, Paint);
	return Mesh;
}

UStaticMeshComponent* Mark(USceneComponent* Under, const TCHAR* Shape, const FVector& At, const FVector& Metres, UMaterialInstanceDynamic* Colour, const FRotator& Turn)
{
	UStaticMeshComponent* Component = NewObject<UStaticMeshComponent>(Under->GetOwner());
	Component->SetStaticMesh(LoadObject<UStaticMesh>(nullptr, Shape));
	Component->SetMaterial(0, Colour); // one for all, so that they are drawn together
	Component->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Component->SetCustomDepthStencilValue(APlace::Vehicle); // a thermal camera sees the lit figures as warm
	Component->SetupAttachment(Under);
	Component->SetRelativeLocationAndRotation(At * 100, Turn);
	Component->SetRelativeScale3D(Metres);
	Component->RegisterComponent();
	return Component;
}

void FFigures::Build(USceneComponent* Under, const FVector& At, double Tall, int32 Count, UMaterialInstanceDynamic* Colour, double Thin)
{
	const double Broad = Tall * 0.59;
	for (int32 Figure = 0; Figure < Count; ++Figure)
	{
		const FVector Of = At + FVector(0, (Figure - (Count - 1) / 2.0) * Broad * 1.6, 0);
		// Top, top right, bottom right, bottom, bottom left, top left and middle, as is usual
		const double Up[] = { 0.5, 0.25, -0.25, -0.5, -0.25, 0.25, 0 }, Right[] = { 0, 0.5, 0.5, 0, -0.5, -0.5, 0 };
		for (int32 B = 0; B < 7; ++B)
		{
			Bars.Add(Mark(Under, Cube, Of + FVector(Up[B] * Tall, Right[B] * Broad, 0), Right[B] == 0 ? FVector(Thin, Broad, 0.001) : FVector(Tall / 2, Thin, 0.001), Colour));
		}
	}
}

void FFigures::MoveTo(double Up)
{
	const double By = Up * 100 - (Bars[0]->GetRelativeLocation().X + Bars[3]->GetRelativeLocation().X) / 2;
	for (UStaticMeshComponent* Bar : Bars)
	{
		Bar->AddRelativeLocation(FVector(By, 0, 0));
	}
}

void FFigures::Write(int32 Number, bool bShown, bool bZeros)
{
	constexpr uint8 Shapes[] = { 0x3f, 0x06, 0x5b, 0x4f, 0x66, 0x6d, 0x7d, 0x07, 0x7f, 0x6f };
	int32 Left = FMath::Max(Number, 0);
	for (int32 Figure = Bars.Num() / 7 - 1, Place = 0; Figure >= 0; --Figure, ++Place, Left /= 10)
	{
		const bool bBlank = !bShown || (Left == 0 && Place > 0 && !bZeros);
		for (int32 B = 0; B < 7; ++B)
		{
			Bars[Figure * 7 + B]->SetVisibility(!bBlank && (Shapes[Left % 10] >> B & 1));
		}
	}
}

void Glow(UStaticMeshComponent* On, const TCHAR* Material, const FLinearColor& Colour)
{
	On->SetCastShadow(false);
	if (UMaterialInterface* Made = LoadObject<UMaterialInterface>(nullptr, *FString::Printf(TEXT("/Game/Look/%s.%s"), Material, Material), nullptr, LOAD_NoWarn))
	{
		UMaterialInstanceDynamic* Mine = UMaterialInstanceDynamic::Create(Made, On);
		Mine->SetVectorParameterValue(TEXT("Color"), Colour);
		On->SetMaterial(0, Mine);
	}
}

void DimRotors(const AActor& Of, double Dark)
{
	Of.ForEachComponent<UStaticMeshComponent>(false, [Dark](UStaticMeshComponent* Part)
	{
		UMaterialInstanceDynamic* Mine = Cast<UMaterialInstanceDynamic>(Part->GetMaterial(0));
		if (Mine && Mine->Parent && Mine->Parent->GetFName() == TEXT("Rotor"))
		{
			Mine->SetVectorParameterValue(TEXT("Color"), FLinearColor(0.018f, 0.018f, 0.02f) * static_cast<float>(FMath::Lerp(1.0, 0.06, Dark)));
		}
	});
}
}
